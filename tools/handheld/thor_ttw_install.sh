#!/usr/bin/env bash
set -euo pipefail

# On-device no-PC Tale of Two Wastelands builder + Thor 60 FPS optimizer for Termux.
# Requires only:
#   - Fallout 3 GOTY (folder OR GOG setup_fallout_3_*.exe)
#   - Fallout: New Vegas Ultimate (folder OR GOG setup_fallout_new_vegas_*.exe)
#   - TTW .mpi (or .7z containing it, downloaded from mod.pub)
#   - ttwright ARM64 binary (built by .github/workflows/ttw-builder.yml)

usage() {
  cat <<'EOF'
Usage:
  thor_ttw_install.sh --fo3 <dir|gog.exe> --fnv <dir|gog.exe> --mpi <file.mpi|file.7z> --dest <out_dir> [options]

Options:
  --ttwright <path>   Path to ttwright ARM64 binary (default: ttwright in PATH or ./ttwright)
  --unpack-bsa        Also unpack TTW BSAs for faster GameNative/FEX loading
  --work <dir>        Staging directory for GOG/7z extraction (default: <dest>/.stage)
  -h, --help          Show this help
EOF
}

FO3=""
FNV=""
MPI=""
DEST=""
TTWRIGHT=""
UNPACK_BSA=0
WORK=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --fo3) FO3="$2"; shift 2 ;;
    --fnv) FNV="$2"; shift 2 ;;
    --mpi) MPI="$2"; shift 2 ;;
    --dest) DEST="$2"; shift 2 ;;
    --ttwright) TTWRIGHT="$2"; shift 2 ;;
    --unpack-bsa) UNPACK_BSA=1; shift ;;
    --work) WORK="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown arg: $1" >&2; usage; exit 2 ;;
  esac
done

if [[ -z "$FO3" || -z "$FNV" || -z "$MPI" || -z "$DEST" ]]; then
  usage
  exit 2
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORK="${WORK:-$DEST/.stage}"
mkdir -p "$DEST" "$WORK"

if command -v termux-wake-lock >/dev/null 2>&1; then
  termux-wake-lock || true
  trap 'termux-wake-unlock >/dev/null 2>&1 || true' EXIT
fi

if [[ -z "$TTWRIGHT" ]]; then
  if command -v ttwright >/dev/null 2>&1; then
    TTWRIGHT="$(command -v ttwright)"
  elif [[ -x "$SCRIPT_DIR/ttwright" ]]; then
    TTWRIGHT="$SCRIPT_DIR/ttwright"
  elif [[ -x "./ttwright" ]]; then
    TTWRIGHT="./ttwright"
  else
    echo "ERROR: ttwright binary not found. Pass --ttwright <path> (build via .github/workflows/ttw-builder.yml)." >&2
    exit 1
  fi
fi

extract_gog_if_exe() {
  local src="$1"
  local out="$2"
  if [[ -d "$src" ]]; then
    echo "$src"
    return
  fi
  if [[ ! -f "$src" ]]; then
    echo "ERROR: Not found: $src" >&2
    exit 1
  fi
  command -v innoextract >/dev/null 2>&1 || {
    echo "ERROR: Install innoextract in Termux first: pkg install innoextract" >&2
    exit 1
  }
  mkdir -p "$out"
  echo "[*] Extracting GOG installer $(basename "$src") -> $out ..." >&2
  innoextract --gog -d "$out" "$src"
  echo "$out"
}

FO3_DIR="$(extract_gog_if_exe "$FO3" "$WORK/fo3")"
FNV_DIR="$(extract_gog_if_exe "$FNV" "$WORK/fnv")"

MPI_FILE="$MPI"
if [[ "${MPI,,}" == *.7z ]]; then
  command -v 7z >/dev/null 2>&1 || {
    echo "ERROR: Install p7zip in Termux first: pkg install p7zip" >&2
    exit 1
  }
  mkdir -p "$WORK/mpi"
  echo "[*] Unpacking $(basename "$MPI") -> $WORK/mpi ..."
  7z x -y "-o$WORK/mpi" "$MPI"
  MPI_FILE="$(find "$WORK/mpi" -maxdepth 3 -iname '*.mpi' | head -n 1)"
  if [[ -z "$MPI_FILE" ]]; then
    echo "ERROR: No .mpi found inside $MPI" >&2
    exit 1
  fi
fi

echo "[1/3] Running ttwright (resumable; plug in charger + fan on max)..."
"$TTWRIGHT" install \
  --mpi "$MPI_FILE" \
  --fo3 "$FO3_DIR" \
  --fnv "$FNV_DIR" \
  --dest "$DEST" \
  --resume

echo "[2/3] Applying AYN Thor 60 FPS tuning..."
if command -v python3 >/dev/null 2>&1 && [[ -f "$SCRIPT_DIR/prepare_ttw_thor.py" ]]; then
  python3 "$SCRIPT_DIR/prepare_ttw_thor.py" "$DEST"
fi

if [[ "$UNPACK_BSA" -eq 1 && -f "$SCRIPT_DIR/bsa_unpack.py" ]]; then
  echo "[3/3] Unpacking BSAs for faster GameNative/FEX loading..."
  python3 "$SCRIPT_DIR/bsa_unpack.py" "$DEST/Data" --verify
fi

echo ""
echo "TTW build complete in: $DEST"
echo "Next:"
echo "  1. Open Diptych -> TTW -> Set up -> One-tap install and select: $DEST"
echo "  2. Inside GameNative, run ttw_thor_setup.bat once, then launch via nvse_loader.exe."
