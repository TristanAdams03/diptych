package com.diptych.app.kh1

import com.diptych.app.net.PressSequenceArgs
import com.diptych.app.net.ServerMsg
import com.diptych.app.net.SpikeData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The slice of the client the session needs; implemented by SpikeClient. */
interface Kh1Link {
    /** Sends `kh1.watch`; returns the command id, or null when not connected. */
    fun watch(regions: List<Region>): String?
    val events: Flow<ServerMsg>

    /**
     * Runs `kh1.pressSequence` and returns its result once the sequence ends; null when nothing was sent (not
     * connected, or no `sequence` feature). The default is a link that cannot press.
     */
    suspend fun pressSequence(args: PressSequenceArgs): ServerMsg.Result? = null
}

/**
 * Keeps the mod's watch matched to the current world and turns state frames into a [MapView].
 * The mod forgets the watch per connection, so it is re-sent after every `welcome`.
 * Frame regions whose offsets are not in the latest watch sent are dropped (they belong to a previous watch),
 * so an old world's chests never show under the new world. Collection is sequential on [scope].
 */
class Kh1Session(
    private val link: Kh1Link,
    private val data: Kh1Data,
    scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    private val _view = MutableStateFlow<MapView?>(null)
    val view: StateFlow<MapView?> = _view.asStateFlow()

    private var watchable = false
    private var currentBuild: String? = null
    // All state below is touched only from the single sequential collector.
    private var watchedWorld: Int? = null
    private var hasWatch = false // a watch for [watchedWorld] was accepted by the link
    private var sentOffsets: Set<Long> = emptySet()
    private var lastState: SpikeData? = null
    private var lastPublishedKey: SpikeData? = null

    init {
        scope.launch { link.events.collect(::onMsg) }
    }

    private fun onMsg(m: ServerMsg) {
        when (m) {
            is ServerMsg.Welcome -> {
                watchable = m.supported && "watch" in m.features
                currentBuild = m.gameBuild
                sentOffsets = emptySet()
                hasWatch = false
                lastPublishedKey = null
                if (watchable) sendWatch(lastState?.world) else publish()
            }
            is ServerMsg.State -> {
                if (m.topic != "kh1.spike") return
                val w = m.data.world
                lastState = m.data
                // A failed send leaves hasWatch false (or the old world), so the next frame retries.
                if (watchable && w != null && (!hasWatch || w != watchedWorld)) sendWatch(w) else publish()
            }
            else -> Unit
        }
    }

    private fun sendWatch(w: Int?) {
        val partyCfg = data.party.forBuild(currentBuild)
        val def = data.world(w)?.forBuild(currentBuild)
        val plan = planWatch(partyCfg, def)
        val regions = plan.regions
        if (!plan.chestsFit) log("kh1 watch: world $w chests exceed the watch limits; watching party only")
        else if (plan.merged > 0 || plan.dropped.isNotEmpty()) {
            log("kh1 watch: world $w merged ${plan.merged} span(s), dropped ${plan.dropped.size} info region(s) " +
                "${plan.dropped.map { "0x%X+%d".format(it.offset, it.length) }}; chests kept")
        }
        if (link.watch(regions) != null) {
            sentOffsets = regions.map { it.offset }.toSet()
            watchedWorld = w
            hasWatch = true
        }
        publish()
    }

    /**
     * Casts the spell with [spellBit] from its shortcut, planned from the latest view (see [planShortcutCast]); for a
     * spell that opens the target picker, [targetIdx] is the party member (0 = Sora). Refused plans send nothing.
     */
    suspend fun castShortcut(spellBit: Int, targetIdx: Int?): CastOutcome =
        runPlan { v -> planShortcutCast(data.party.forBuild(currentBuild), spellBit, targetIdx, v.party.size, v) }

    /**
     * Uses the equipped item [itemId] via the Battle Command Menu `Items` submenu (see [planItemUse]); for a
     * single-target item, [targetIdx] is the party member (0 = Sora). Refused plans send nothing.
     */
    suspend fun useItem(itemId: Int, targetIdx: Int?): CastOutcome =
        runPlan { v -> planItemUse(data.party.forBuild(currentBuild), itemId, targetIdx, v.party.size, v) }

    private suspend fun runPlan(plan: (MapView) -> CastPlan): CastOutcome {
        val v = _view.value ?: return CastOutcome.Refused(BUSY_UNKNOWN)
        return when (val p = plan(v)) {
            is CastPlan.Refused -> CastOutcome.Refused(p.reason)
            is CastPlan.Ready -> link.pressSequence(p.args)?.let { CastOutcome.Sent(it) } ?: CastOutcome.NotSent
        }
    }

    private fun publish() {
        val s = lastState ?: return
        val rawRegions = s.regions
        val effective = if (rawRegions == null || rawRegions.all { it.offset in sentOffsets }) s
        else s.copy(regions = rawRegions.filter { it.offset in sentOffsets })
        val key = effective.steady()
        if (key == lastPublishedKey && _view.value != null) return
        lastPublishedKey = key
        _view.value = buildMapView(data, effective, currentBuild)
    }
}
