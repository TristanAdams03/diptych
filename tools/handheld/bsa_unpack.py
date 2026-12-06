#!/usr/bin/env python3
"""Rewrite Fallout 3 / New Vegas / TTW BSA (version 104, and v103) archives with every file stored uncompressed.

Why: on the AYN Thor the game's x86 zlib runs under FEX emulation, so decompressing BSA
contents on cell loads costs real CPU time. Storing the files uncompressed trades storage
for CPU. Pure stdlib (struct + zlib), so it runs on a PC or in Termux on the handheld.

Format (v104; UESP "Oblivion Mod:BSA File Format", Fallout 3/NV differences):
  header (36 B): "BSA\\0", version, folderRecordOffset, archiveFlags, folderCount, fileCount,
                 totalFolderNameLength, totalFileNameLength, fileFlags
  folder records (16 B each): hash u64, fileCount u32, offset u32
  per folder: [bzstring folder name if archiveFlags & 0x1] + file records (16 B each):
              hash u64, size u32 (bit 30 = "compression differs from archive default"), offset u32
  file name block [if archiveFlags & 0x2]: totalFileNameLength bytes of NUL-terminated names
  file data: [bstring full path if archiveFlags & 0x100] + ([u32 originalSize] + zlib) | raw

Only the archive flag 0x4, the file records' size/offset fields and the data area change;
hashes, names, folder records and the header layout are copied byte-for-byte. The rewritten
archive keeps the original's timestamps (the engine uses BSA timestamps when resolving
loose-file vs archive conflicts).
"""

from __future__ import annotations

import argparse
import os
import shutil
import struct
import sys
import zlib
from dataclasses import dataclass, field
from pathlib import Path
from typing import BinaryIO, Iterator

MAGIC = b"BSA\x00"
VERSION_FO3_FNV = 104
VERSION_OBLIVION = 103  # FNV also loads v103 archives; some mods still ship them
SUPPORTED_VERSIONS = (VERSION_OBLIVION, VERSION_FO3_FNV)

HEADER = struct.Struct("<4sIIIIIIII")
FOLDER_RECORD = struct.Struct("<QII")
FILE_RECORD = struct.Struct("<QII")
U32 = struct.Struct("<I")

FLAG_DIR_NAMES = 0x0001
FLAG_FILE_NAMES = 0x0002
FLAG_COMPRESSED = 0x0004
FLAG_XBOX360 = 0x0040
FLAG_EMBED_NAMES = 0x0100
FLAG_XMEM = 0x0200

SIZE_TOGGLE = 0x40000000  # file compression is the inverse of the archive default
SIZE_HIGH = 0x80000000  # kept as-is on rewrite
SIZE_MASK = 0x3FFFFFFF

# Offsets are u32; the FO3/FNV engine is widely reported to fail on archives over 2 GiB.
SAFE_ARCHIVE_LIMIT = 0x7FFFFFFF
HARD_ARCHIVE_LIMIT = 0xFFFFFFFF

BACKUP_SUFFIX = ".bak"
TMP_SUFFIX = ".tmp-uncompress"


class BsaError(Exception):
    """Archive is not a supported BSA, or its contents are inconsistent."""


@dataclass
class BsaFile:
    path: str  # "folder\\name" when names are present, else "#<index>"
    record_pos: int  # absolute position of this file's 16-byte record
    name_hash: int
    size_field: int  # raw u32 as stored (flags included)
    offset: int
    compressed: bool

    @property
    def stored_size(self) -> int:
        return self.size_field & SIZE_MASK


@dataclass
class BsaInfo:
    path: Path
    version: int
    archive_flags: int
    file_flags: int
    header_end: int  # first byte after the name block (where the data area starts)
    files: list[BsaFile] = field(default_factory=list)

    @property
    def embeds_names(self) -> bool:
        # 0x100 only means "embedded file names" from v104 on (in v103 it is an unrelated bit).
        return self.version >= VERSION_FO3_FNV and bool(self.archive_flags & FLAG_EMBED_NAMES)

    @property
    def compressed_count(self) -> int:
        return sum(1 for f in self.files if f.compressed)


@dataclass
class UncompressResult:
    path: Path
    status: str  # "uncompressed" | "skipped" | "dry-run"
    files_total: int = 0
    files_decompressed: int = 0
    old_size: int = 0
    new_size: int = 0
    backup: Path | None = None
    reason: str = ""


def _read_exact(fh: BinaryIO, n: int, what: str) -> bytes:
    data = fh.read(n)
    if len(data) != n:
        raise BsaError(f"truncated archive while reading {what}")
    return data


def _read_header(fh: BinaryIO) -> tuple:
    return HEADER.unpack(_read_exact(fh, HEADER.size, "header"))


def parse_bsa(path: Path) -> BsaInfo:
    """Parse the directory of a v104 BSA (no file data is read)."""
    path = Path(path)
    file_size = path.stat().st_size
    with path.open("rb") as fh:
        magic, version, folder_off, aflags, n_folders, n_files, folder_names_len, file_names_len, fflags = _read_header(fh)
        if magic != MAGIC:
            raise BsaError(f"{path.name}: not a BSA (magic {magic!r})")
        if version not in SUPPORTED_VERSIONS:
            raise BsaError(f"{path.name}: BSA version {version} is not 103/104 (Oblivion / Fallout 3 / New Vegas)")
        if aflags & FLAG_XBOX360:
            raise BsaError(f"{path.name}: Xbox 360 (big-endian) archives are not supported")
        # FLAG_XMEM (0x200) only selects the XMem codec together with the Xbox flag rejected above;
        # PC archives (and v103, where 0x200 means something else) always use zlib.
        if folder_off != HEADER.size:
            raise BsaError(f"{path.name}: unexpected folder record offset {folder_off}")

        fh.seek(folder_off)
        folders = [FOLDER_RECORD.unpack(_read_exact(fh, FOLDER_RECORD.size, "folder records")) for _ in range(n_folders)]
        if sum(count for _, count, _ in folders) != n_files:
            raise BsaError(f"{path.name}: folder file counts do not add up to {n_files}")

        default_compressed = bool(aflags & FLAG_COMPRESSED)
        pending: list[tuple[str, int, int, int, int]] = []  # folder, record_pos, hash, size, offset
        for _, count, _ in folders:
            folder_name = ""
            if aflags & FLAG_DIR_NAMES:
                (n,) = struct.unpack("<B", _read_exact(fh, 1, "folder name length"))
                folder_name = _read_exact(fh, n, "folder name").rstrip(b"\x00").decode("cp1252", "replace")
            for _ in range(count):
                pos = fh.tell()
                h, size, off = FILE_RECORD.unpack(_read_exact(fh, FILE_RECORD.size, "file records"))
                pending.append((folder_name, pos, h, size, off))

        names: list[str] = []
        if aflags & FLAG_FILE_NAMES:
            block = _read_exact(fh, file_names_len, "file name block")
            names = [n.decode("cp1252", "replace") for n in block.split(b"\x00")[:n_files]]
            if len(names) != n_files:
                raise BsaError(f"{path.name}: file name block has {len(names)} names, expected {n_files}")
        header_end = fh.tell()

    info = BsaInfo(path=path, version=version, archive_flags=aflags, file_flags=fflags, header_end=header_end)
    for i, (folder, pos, h, size, off) in enumerate(pending):
        name = names[i] if names else f"#{i}"
        full = f"{folder}\\{name}" if folder else name
        stored = size & SIZE_MASK
        if off < header_end or off + stored > file_size:
            raise BsaError(f"{path.name}: file {full!r} points outside the archive")
        compressed = default_compressed != bool(size & SIZE_TOGGLE)
        info.files.append(BsaFile(full, pos, h, size, off, compressed))
    return info


def _split_blob(info: BsaInfo, f: BsaFile, blob: bytes) -> tuple[bytes, bytes]:
    """Split stored file bytes into (embedded-name prefix, payload)."""
    if not info.embeds_names:
        return b"", blob
    if not blob:
        raise BsaError(f"{f.path!r}: missing embedded name")
    n = blob[0]
    if 1 + n > len(blob):
        raise BsaError(f"{f.path!r}: embedded name overruns the file data")
    return blob[: 1 + n], blob[1 + n :]


def _payload_original_size(info: BsaInfo, f: BsaFile, fh: BinaryIO) -> tuple[int, int]:
    """Return (prefix_len, original_size) reading only the few header bytes of a file."""
    fh.seek(f.offset)
    prefix_len = 0
    if info.embeds_names:
        prefix_len = 1 + _read_exact(fh, 1, "embedded name length")[0]
        fh.seek(f.offset + prefix_len)
    payload_len = f.stored_size - prefix_len
    if payload_len < 0:
        raise BsaError(f"{f.path!r}: stored size smaller than its embedded name")
    if not f.compressed:
        return prefix_len, payload_len
    if payload_len < 4:
        raise BsaError(f"{f.path!r}: compressed entry too short")
    (orig,) = U32.unpack(_read_exact(fh, 4, "original size"))
    return prefix_len, orig


def _decode(info: BsaInfo, f: BsaFile, fh: BinaryIO) -> tuple[bytes, bytes]:
    """Return (embedded-name prefix, uncompressed payload) for one file."""
    fh.seek(f.offset)
    blob = _read_exact(fh, f.stored_size, f"data of {f.path!r}")
    prefix, payload = _split_blob(info, f, blob)
    if not f.compressed:
        return prefix, payload
    if len(payload) < 4:
        raise BsaError(f"{f.path!r}: compressed entry too short")
    (orig,) = U32.unpack_from(payload)
    try:
        data = zlib.decompress(payload[4:])
    except zlib.error as exc:
        raise BsaError(f"{f.path!r}: zlib error: {exc}") from exc
    if len(data) != orig:
        raise BsaError(f"{f.path!r}: decompressed {len(data)} bytes, header says {orig}")
    return prefix, data


def iter_files(path: Path) -> Iterator[tuple[str, bytes]]:
    """Yield (path, uncompressed bytes) for every file, in directory order."""
    info = parse_bsa(path)
    with Path(path).open("rb") as fh:
        for f in info.files:
            yield f.path, _decode(info, f, fh)[1]


def uncompress_bsa(
    path: Path,
    backup: bool = True,
    dry_run: bool = False,
    allow_over_2gib: bool = False,
) -> UncompressResult:
    """Rewrite `path` with every file uncompressed. Skips archives with nothing compressed.

    The new archive is written to a temp file next to the original and only swapped in once it
    is complete; on any error the original is left untouched. With `backup`, the original is
    kept as `<name>.bak` (an existing .bak is never overwritten: it is the pristine original).
    """
    path = Path(path)
    info = parse_bsa(path)
    old_size = path.stat().st_size
    res = UncompressResult(path=path, status="skipped", files_total=len(info.files), old_size=old_size, new_size=old_size)
    if info.compressed_count == 0:
        res.reason = "already uncompressed"
        return res

    # Pass 1: exact output size from the stored original sizes (only a few bytes per file read).
    with path.open("rb") as fh:
        sizes = {}
        new_size = info.header_end
        for f in info.files:
            prefix_len, orig = _payload_original_size(info, f, fh)
            if prefix_len + orig > SIZE_MASK:
                raise BsaError(f"{f.path!r}: uncompressed size {orig} does not fit a BSA file record")
            sizes[f.record_pos] = prefix_len + orig
            new_size += prefix_len + orig
    limit = HARD_ARCHIVE_LIMIT if allow_over_2gib else SAFE_ARCHIVE_LIMIT
    if new_size > limit:
        res.reason = f"uncompressed archive would be {new_size} bytes (> {limit}); left compressed"
        return res
    res.new_size = new_size
    res.files_decompressed = info.compressed_count
    if dry_run:
        res.status = "dry-run"
        return res

    free = shutil.disk_usage(path.parent).free
    if free < new_size + (1 << 20):
        raise BsaError(f"{path.name}: needs {new_size} bytes free next to the archive, only {free} available")

    tmp = path.with_name(path.name + TMP_SUFFIX)
    try:
        with path.open("rb") as src, tmp.open("w+b") as dst:
            dst.write(_read_exact(src, info.header_end, "header region"))
            new_records: dict[int, tuple[int, int, int]] = {}
            for f in sorted(info.files, key=lambda x: x.offset):  # keep the original data order
                prefix, data = _decode(info, f, src)
                out_off = dst.tell()
                dst.write(prefix)
                dst.write(data)
                stored = len(prefix) + len(data)
                if stored != sizes[f.record_pos]:
                    raise BsaError(f"{f.path!r}: size changed between passes")
                new_records[f.record_pos] = (f.name_hash, (f.size_field & SIZE_HIGH) | stored, out_off)
            if dst.tell() != new_size:
                raise BsaError(f"{path.name}: wrote {dst.tell()} bytes, expected {new_size}")

            dst.seek(12)  # archiveFlags: compressed-by-default off; every record now says "raw"
            dst.write(U32.pack(info.archive_flags & ~FLAG_COMPRESSED))
            for pos, rec in new_records.items():
                dst.seek(pos)
                dst.write(FILE_RECORD.pack(*rec))
            dst.flush()
            os.fsync(dst.fileno())
        shutil.copystat(path, tmp)

        check = parse_bsa(tmp)
        if check.compressed_count or len(check.files) != len(info.files):
            raise BsaError(f"{path.name}: rewritten archive failed its self-check")

        if backup:
            bak = path.with_name(path.name + BACKUP_SUFFIX)
            if not bak.exists():
                os.replace(path, bak)
            res.backup = bak
        os.replace(tmp, path)
    except BaseException:
        tmp.unlink(missing_ok=True)
        raise

    res.status = "uncompressed"
    return res


def find_bsas(root: Path) -> list[Path]:
    """All *.bsa under `root` (case-insensitive), excluding backups and temp files."""
    root = Path(root)
    if root.is_file():
        return [root]
    return sorted(p for p in root.rglob("*") if p.is_file() and p.suffix.lower() == ".bsa")


def uncompress_tree(
    root: Path,
    backup: bool = True,
    dry_run: bool = False,
    allow_over_2gib: bool = False,
    log=print,
) -> list[UncompressResult]:
    results = []
    for bsa in find_bsas(root):
        try:
            r = uncompress_bsa(bsa, backup=backup, dry_run=dry_run, allow_over_2gib=allow_over_2gib)
        except BsaError as exc:
            log(f"  ! {bsa.name}: {exc}")
            r = UncompressResult(path=bsa, status="skipped", reason=str(exc))
        else:
            mib = (r.new_size - r.old_size) / (1 << 20)
            detail = r.reason or f"{r.files_decompressed}/{r.files_total} files, {mib:+.1f} MiB"
            log(f"  {r.status:>12}  {bsa.name}  ({detail})")
        results.append(r)
    return results


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Rewrite FO3/FNV/TTW BSA (v103/v104) archives uncompressed.")
    ap.add_argument("paths", nargs="+", type=Path, help="BSA files or folders to scan (e.g. the game's Data folder)")
    ap.add_argument("--no-backup", action="store_true", help="do not keep the original as <name>.bsa.bak")
    ap.add_argument("--dry-run", action="store_true", help="report what would change without writing")
    ap.add_argument(
        "--allow-over-2gib",
        action="store_true",
        help="allow output archives between 2 and 4 GiB (the engine may not load them)",
    )
    args = ap.parse_args(argv)
    failed = False
    for p in args.paths:
        if not p.exists():
            print(f"not found: {p}", file=sys.stderr)
            failed = True
            continue
        print(f"{p}:")
        for r in uncompress_tree(p, backup=not args.no_backup, dry_run=args.dry_run, allow_over_2gib=args.allow_over_2gib):
            failed = failed or (r.status == "skipped" and r.reason not in ("", "already uncompressed") and "left compressed" not in r.reason)
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
