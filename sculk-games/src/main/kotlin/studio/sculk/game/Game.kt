package studio.sculk.game

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.task.delayed
import studio.sculk.task.repeating
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantLock

/**
 * One running game of a [GameSpec]: its state, its participants and teams, and the scope everything
 * it starts belongs to. Started by [Games.start] or a [GamePool]; ends with [end], [close] or its
 * scope, and then releases every participant so the platform can restore them.
 *
 * Thread-safe. Every change is made under the game's lock, and handlers run to completion one at a
 * time: a transition, join or end asked for inside a handler happens after it returns, in the order
 * asked. Handlers must therefore be short and never block; on Folia they run on the thread that
 * changed the game, so world work for a player goes to that player's thread. Reads such as [state]
 * and [participants] are lock-free snapshots. A handler that throws, a cancellation included, is reported
 * to the scope's failure handler and the game goes on.
 *
 * A handler never waits for another game. What it asks of one happens at once when that game is free;
 * while another thread is changing it, the change is made as soon as the handler's own game is free
 * again, in the order asked, and [leave] and [eliminate] answer for the moment they were asked. Only a
 * [join], [spectate] or [chooseTeam], whose answer cannot wait, fails then with
 * [SculkFailure.OperationFailed]: ask again on a later tick, or queue the member in a [GamePool].
 */
@SculkExperimental
public class Game<S : Any> internal constructor(
    public val spec: GameSpec<S>,
    /** The spec's id and a number, such as `duel-3`. */
    public val name: String,
    /** Where it is played, or null when it was started without a venue. */
    public val venue: GameVenue?,
    /** The platform it runs on. */
    public val host: GameHost,
    parent: SculkScope,
    private val games: Games,
) : SculkHandle {
    public val id: UUID = UUID.randomUUID()

    /** Closes when the game ends; every state and participant scope is a child of it. */
    public val scope: SculkScope = parent.child("game/$name")

    // Lock order: one game, then locks that call nothing back (a pool's, a player lane's). Held while handlers, event
    // listeners and GameHost calls run, so they may call back. A thread inside a game never waits for another one, and
    // end listeners, pool work and what a busy game was asked run after it left every game (GameTurn).
    private val lock = ReentrantLock()
    private val steps = ArrayDeque<() -> Unit>()

    // Whether anything but an event listener used the game since the change listeners were last told.
    private var touched = false

    private val byId = ConcurrentHashMap<UUID, GameParticipant>()

    @Volatile private var roster: List<GameParticipant> = emptyList()
    private var joins = 0L

    @Volatile private var current: S = spec.initial
    private var currentSpec: StateSpec<S>? = null
    private var stateContext: GameContext<S, S>? = null

    // One per stay in a state, and one between two states, so nothing of a state that was left still counts as current.
    @Volatile private var generation = 0L
    private var timer: RunningTimer<S>? = null

    @Volatile private var frame: CountdownFrame? = null

    @Volatile private var ending = false

    @Volatile private var ended = false
    private val data = ConcurrentHashMap<GameKey<*>, Any>()
    private val endListeners = mutableListOf<() -> Unit>()
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()
    private val gameEvents by lazy { GameEvents(host.events(this, scope), this, null) }

    /** The game's teams, in the order the spec declared them; empty without teams. */
    public val teams: List<GameTeam> = spec.teams?.teams?.map { GameTeam(it, this) }.orEmpty()

    init {
        // A game closed with its parent scope, such as the plugin's on disable, still releases every participant.
        scope.resources.onClosing { change { finish() } }
    }

    /** The current state. */
    public val state: S get() = current

    /** Whether the game has ended. */
    public val isEnded: Boolean get() = ended

    /** Everyone in the game, players and spectators, in join order. */
    public val participants: List<GameParticipant> get() = roster

    /** The participants who play, disconnected ones whose place is kept included, in join order. */
    public val players: List<GameParticipant> get() = roster.filter { it.isPlaying }

    /** The participants who watch, eliminated players included, in join order. */
    public val spectators: List<GameParticipant> get() = roster.filter { !it.isPlaying }

    /** The state's timer or countdown as it stands, or null when the state has none running. */
    public val countdown: CountdownFrame? get() = frame

    /** Whether a member could join now: the state takes joins, there is room and the game has not ended. */
    public val acceptsJoins: Boolean get() = !ending && spec.acceptsJoins(current) && players.size < spec.maxPlayers && hasTeamRoom()

    /** The participant with [id], or null when they are not in this game. */
    public fun participant(id: UUID): GameParticipant? = byId[id]

    /** This game's value for [key], made on first read. Any thread; the value itself is shared, not copied. */
    public fun <T : Any> data(key: GameKey<T>): T = dataOf(data, key)

    /** The team with [id], or null when the game has none by that id. */
    public fun team(id: String): GameTeam? = teams.firstOrNull { it.id == id }

    /**
     * Adds [member] as a player. Refused with [GameRefused] when the game has ended
     * ([GameRefused.Reason.ENDED]), its state takes no joins ([GameRefused.Reason.IN_PROGRESS]), it
     * or every team is full ([GameRefused.Reason.FULL]), the member lacks the spec's permission or its
     * admit rule turns them away ([GameRefused.Reason.NOT_PERMITTED]), or they are in a game of the
     * same [Games] already ([GameRefused.Reason.ALREADY_JOINED]). A disconnected player of this game
     * whose place is kept gets it back instead. The platform saves the member's state before
     * anything of the game happens to them; `onJoin` handlers run once the current one returns.
     */
    public fun join(member: GameMember): SculkResult<GameParticipant> = locked({ busy("join") }) {
        val existing = byId[member.id]
        when {
            existing != null && !existing.isConnected -> {
                reconnect(existing, member)
                SculkResult.success(existing)
            }

            existing != null -> refused(member, GameRefused.Reason.ALREADY_JOINED)

            else -> admission(member, ParticipantRole.PLAYER) ?: admit(member, ParticipantRole.PLAYER)
        }
    }

    /**
     * Adds [member] as a spectator, in any state. Refused as [join] is, except that a running game
     * and a full one take spectators, and with [GameRefused.Reason.NO_SPECTATORS] when the spec takes none.
     */
    public fun spectate(member: GameMember): SculkResult<GameParticipant> = locked({ busy("spectate") }) {
        if (byId.containsKey(member.id)) {
            refused(member, GameRefused.Reason.ALREADY_JOINED)
        } else {
            admission(member, ParticipantRole.SPECTATOR) ?: admit(member, ParticipantRole.SPECTATOR)
        }
    }

    /**
     * Removes the participant with [id] for [reason], [LeaveReason.LEFT] or [LeaveReason.KICKED];
     * the platform restores them. False when they are not in the game.
     */
    public fun leave(id: UUID, reason: LeaveReason = LeaveReason.LEFT): Boolean {
        require(reason == LeaveReason.LEFT || reason == LeaveReason.KICKED) {
            "A caller removes a participant as LEFT or KICKED, not $reason."
        }
        return changeLater({ leave(id, reason) }, { byId.containsKey(id) }) {
            val participant = byId[id]
            if (participant != null) remove(participant, reason)
            participant != null
        }
    }

    /** Removes [participant] itself as [LeaveReason.LEFT], and never someone who joined since with the same id. */
    internal fun withdraw(participant: GameParticipant) {
        change { if (byId[participant.id] === participant) remove(participant, LeaveReason.LEFT) }
    }

    /**
     * Makes the player with [id] a spectator for the rest of the game and runs `onEliminate`. False
     * when they are not a player of this game.
     */
    public fun eliminate(id: UUID): Boolean = changeLater({ eliminate(id) }, { byId[id]?.isPlaying == true }) {
        val participant = byId[id]?.takeIf { it.isPlaying }
        if (participant != null) {
            participant.role = ParticipantRole.SPECTATOR
            participant.isEliminated = true
            guarded { host.roleChanged(this, participant) }
            later { notify(participant) { hooks -> hooks.eliminate } }
            rosterChanged()
        }
        participant != null
    }

    /**
     * Leaves the current state and enters [to], once the handler running now returns, or at once
     * outside a handler: the old state's `onExit` runs and its scope closes, then the new state's
     * timer starts and its `onEnter` runs. Entering the state the game is in leaves and enters it
     * again. Ignored once the game is ending.
     */
    public fun transition(to: S) {
        change { if (!ending) later { enter(to) } }
    }

    /** Ends the game once the handler running now returns, or at once outside a handler; see [Game]. Idempotent. */
    public fun end() {
        change { requestEnd() }
    }

    override fun close() {
        end()
    }

    /** Cuts the running countdown or timer to at most [ticks], as when a lobby fills up. Nothing happens without one. */
    public fun shortenCountdown(ticks: Int) {
        require(ticks >= 1) { "A countdown is cut to at least one tick, not $ticks." }
        change {
            val running = timer
            if (running != null && !running.done && ticks < running.remaining) {
                running.remaining = ticks
                publish(running)
            }
        }
    }

    /**
     * Puts the player with [id] on the team [team]. Refused with [GameRefused] when they are not a
     * player ([GameRefused.Reason.NOT_A_PLAYER]), the game has no such team
     * ([GameRefused.Reason.UNKNOWN_TEAM]), it is full ([GameRefused.Reason.TEAM_FULL]) or it would have
     * more than `maxImbalance` players more than the smallest team ([GameRefused.Reason.TEAM_UNBALANCED]).
     */
    public fun chooseTeam(id: UUID, team: String): SculkResult<GameTeam> = locked({ busy("choose a team in") }) {
        val participant = byId[id]?.takeIf { it.isPlaying }
        val chosen = team(team)
        val rules = spec.teams
        when {
            participant == null -> GameRefused(name, id.toString(), GameRefused.Reason.NOT_A_PLAYER)

            chosen == null || rules == null ->
                GameRefused(name, participant.name, GameRefused.Reason.UNKNOWN_TEAM, "it has no team '$team'")

            participant.team === chosen -> SculkResult.success(chosen)

            rules.maxPerTeam?.let { chosen.players.size >= it } == true -> GameRefused(name, participant.name, GameRefused.Reason.TEAM_FULL)

            unbalancedBy(participant, chosen, rules.maxImbalance) -> GameRefused(name, participant.name, GameRefused.Reason.TEAM_UNBALANCED)

            else -> {
                participant.team = chosen
                SculkResult.success(chosen)
            }
        }
    }

    /**
     * Puts every player without a team on the smallest one, then moves the latest joiners from the
     * largest teams to the smallest until no two differ by more than one, within `maxPerTeam`.
     * Players who chose a team keep it unless levelling needs them. Nothing happens without teams.
     */
    public fun balanceTeams() {
        change {
            val rules = spec.teams ?: return@change
            val playing = players
            val placed = TeamBalancer.balance(playing.map { player -> player.team?.let(teams::indexOf) }, teams.size, rules.maxPerTeam)
            playing.forEachIndexed { index, player -> placed[index]?.let { player.team = teams[it] } }
        }
    }

    internal fun start() {
        change {
            later {
                val context = gameContext()
                spec.onStart.forEach { hook -> guarded { hook(context) } }
                enter(spec.initial)
            }
        }
    }

    /** Ends a game whose start threw [failure], releasing whoever joined before it did. */
    internal fun abandon(failure: Throwable) {
        try {
            change {
                steps.clear()
                finish()
            }
        } catch (further: Throwable) {
            if (further !== failure) failure.addSuppressed(further)
        }
    }

    internal fun disconnect(id: UUID) {
        change {
            val participant = byId[id] ?: return@change
            if (!participant.isConnected) return@change
            val policy = spec.rejoin
            if (!participant.isPlaying || ending || spec.acceptsJoins(current) || policy is RejoinPolicy.Never) {
                remove(participant, LeaveReason.DISCONNECTED)
                return@change
            }
            participant.isConnected = false
            guarded { host.disconnected(this, participant) }
            if (policy is RejoinPolicy.Within) {
                participant.grace = participant.scope.delayed(policy.ticks) {
                    change { if (byId[id] === participant && !participant.isConnected) remove(participant, LeaveReason.DISCONNECTED) }
                }
            }
            later { notify(participant) { hooks -> hooks.disconnect } }
            rosterChanged()
        }
    }

    internal fun reconnect(member: GameMember): Boolean = changeLater({ reconnect(member) }, { byId[member.id]?.isConnected == false }) {
        val participant = byId[member.id]?.takeIf { !it.isConnected }
        if (participant != null) reconnect(participant, member)
        participant != null
    }

    /**
     * Runs [action] exactly once, after the game has ended, released everyone and left its lock free; at once
     * when it already has. Never inside a handler of any game.
     */
    internal fun whenEnded(action: () -> Unit) {
        change { endListeners += action }
    }

    internal fun whenChanged(action: () -> Unit) {
        changeListeners += action
    }

    // Queued like every other handler, so a transition the action asks for waits until it returns.
    internal fun runIfCurrent(generation: Long?, action: () -> Unit) {
        change {
            later { if (!ending && (generation == null || generation == this.generation)) guarded(action) }
        }
    }

    /**
     * Runs [action], an event listener of the state entered as [generation] or of the whole game when null, unless
     * that is over. On this thread before returning, as it may still cancel its event, and as a handler otherwise:
     * what it asks of the game waits for it. Inside another game while this one is busy there is no lock to
     * wait for, so only the check is left.
     */
    internal fun runListener(generation: Long?, action: () -> Unit) {
        if (!GameTurn.enter(lock)) {
            if (isCurrent(generation)) action()
            return
        }
        try {
            if (isCurrent(generation)) action()
        } finally {
            leaveLock()
        }
    }

    private fun isCurrent(generation: Long?): Boolean = if (generation == null) !ended else generation == this.generation

    // Holds the lock while the block runs. [whenBusy] answers instead when this thread is inside another game and this one
    // is changing on another thread, or has a change waiting already that the block would overtake.
    private inline fun <R> locked(whenBusy: () -> R, block: () -> R): R {
        val behind = !lock.isHeldByCurrentThread && GameTurn.isWaitingFor(lock)
        if (behind || !GameTurn.enter(lock)) return whenBusy()
        try {
            touched = true
            return block()
        } finally {
            leaveLock()
        }
    }

    private fun change(block: () -> Unit) {
        locked({ GameTurn.afterwards(lock) { change(block) } }, block)
    }

    // A change with an answer: made by [again] once this thread is free when the game is busy, and answered by [now] until then.
    private inline fun changeLater(noinline again: () -> Unit, now: () -> Boolean, block: () -> Boolean): Boolean = locked(
        {
            GameTurn.afterwards(lock, again)
            now()
        },
        block,
    )

    private fun busy(action: String): SculkFailure = SculkFailure.OperationFailed(
        "$action $name from a handler of another game",
        IllegalStateException("it is changing on another thread, which a handler cannot wait for"),
        "Ask again on a later tick, or queue the member in a pool.",
    )

    // Only the outermost use drains: until then a handler, a listener or a GameHost call up this thread's stack still
    // runs, and runs to completion before anything it asked for. The end listeners are claimed under the lock, after
    // the steps, so the thread that ended the game tells them once it released everyone, and no other thread does.
    private fun leaveLock() {
        try {
            if (lock.holdCount == 1) {
                try {
                    drain()
                } finally {
                    announce()
                }
            }
        } finally {
            GameTurn.exit(lock)
        }
    }

    private fun announce() {
        if (ended) {
            endListeners.forEach { listener -> GameTurn.afterwards { guarded(listener) } }
            endListeners.clear()
        }
        if (touched) changeListeners.forEach { listener -> GameTurn.afterwards { guarded(listener) } }
        touched = false
    }

    private fun later(step: () -> Unit) {
        steps.addLast(step)
    }

    private fun drain() {
        while (true) {
            val step = steps.removeFirstOrNull() ?: break
            guarded(step)
        }
    }

    // A handler that throws is reported to the scope's failure handler and never wedges the game. Handlers do not
    // suspend, so a cancellation one throws, as from reading a cancelled future, is not the caller's: it is reported too.
    private inline fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            val context = scope.coroutineContext
            context[CoroutineExceptionHandler]?.handleException(context, failure) ?: throw failure
        }
    }

    private fun gameContext(): GameContext<S, S> = GameContext(this, current, scope, null) { gameEvents }

    private fun refused(member: GameMember, reason: GameRefused.Reason, detail: String? = null): GameRefused =
        GameRefused(name, member.name, reason, detail)

    private fun admission(member: GameMember, role: ParticipantRole): GameRefused? {
        if (ending) return refused(member, GameRefused.Reason.ENDED)
        if (role == ParticipantRole.PLAYER) {
            if (!spec.acceptsJoins(current)) return refused(member, GameRefused.Reason.IN_PROGRESS)
            if (players.size >= spec.maxPlayers || !hasTeamRoom()) return refused(member, GameRefused.Reason.FULL)
        } else if (!spec.spectators) {
            return refused(member, GameRefused.Reason.NO_SPECTATORS)
        }
        return admissionRules(spec, name, member)
    }

    private fun admit(member: GameMember, role: ParticipantRole): SculkResult<GameParticipant> {
        if (games.gameOf(member.id) != null) return refused(member, GameRefused.Reason.ALREADY_JOINED)
        // Made before the claim: a closing scope refuses it, while the end still waits for this lock, and a claim made
        // first would then be nobody's to give back.
        val participantScope = try {
            scope.child("participant/${member.name}")
        } catch (closing: IllegalStateException) {
            return refused(member, GameRefused.Reason.ENDED)
        }
        if (!games.claim(member.id, this)) {
            participantScope.close()
            return refused(member, GameRefused.Reason.ALREADY_JOINED)
        }
        val participant = GameParticipant(member, this, participantScope, joins++)
        participant.role = role
        byId[member.id] = participant
        roster = roster + participant
        val rules = spec.teams
        if (role == ParticipantRole.PLAYER && rules?.assignment == TeamAssignment.ON_JOIN) {
            TeamBalancer.smallest(teams.map { it.players.size }, rules.maxPerTeam)?.let { participant.team = teams[it] }
        }
        guarded { host.admitted(this, participant) }
        later { notify(participant) { hooks -> hooks.join } }
        rosterChanged()
        return SculkResult.success(participant)
    }

    private fun reconnect(participant: GameParticipant, member: GameMember) {
        participant.member = member
        participant.isConnected = true
        participant.grace?.cancel()
        participant.grace = null
        guarded { host.reconnected(this, participant) }
        later { notify(participant) { hooks -> hooks.rejoin } }
        rosterChanged()
    }

    private fun remove(participant: GameParticipant, reason: LeaveReason) {
        if (byId.remove(participant.id, participant)) {
            roster = roster - participant
            participant.grace?.cancel()
            guarded { host.released(this, participant, reason) }
            games.release(participant.id, this)
            later {
                val context = gameContext()
                spec.hooks.leave.forEach { hook -> guarded { hook(context, participant, reason) } }
                val state = stateContext
                if (state != null) currentSpec?.hooks?.leave?.forEach { hook -> guarded { hook(state, participant, reason) } }
                guarded { participant.scope.close() }
            }
            rosterChanged()
        }
    }

    private fun notify(participant: GameParticipant, hooks: (Hooks<S>) -> List<(GameContext<S, S>, GameParticipant) -> Unit>) {
        val context = gameContext()
        hooks(spec.hooks).forEach { hook -> guarded { hook(context, participant) } }
        val state = stateContext ?: return
        currentSpec?.hooks?.let(hooks)?.forEach { hook -> guarded { hook(state, participant) } }
    }

    private fun rosterChanged() {
        checkMinimum()
        if (spec.endWhenEmpty && !ending && stateContext != null && players.isEmpty() && !spec.acceptsJoins(current)) requestEnd()
    }

    private fun requestEnd() {
        if (ending) return
        ending = true
        later { finish() }
    }

    private fun enter(to: S) {
        if (ending) return
        leaveState()
        current = to
        val generation = nextGeneration()
        val stateSpec = spec.stateFor(to)
        currentSpec = stateSpec
        val stateScope = scope.child("state/${stateSpec?.description ?: to}")
        val context = GameContext(this, to, stateScope, generation) { GameEvents(host.events(this, stateScope), this, generation) }
        stateContext = context
        if (stateSpec != null) {
            stateSpec.timer?.let { startTimer(it, context, generation) }
            stateSpec.every.forEach { repeat ->
                stateScope.repeating(repeat.periodTicks, initialDelayTicks = repeat.periodTicks) {
                    runIfCurrent(generation) { repeat.action(context) }
                }
            }
            stateSpec.enter.forEach { hook -> guarded { hook(context) } }
        }
        if (this.generation == generation) rosterChanged()
    }

    // Only written under the lock; volatile for a listener that cannot take it.
    private fun nextGeneration(): Long = (generation + 1).also { generation = it }

    private fun leaveState() {
        val context = stateContext ?: return
        currentSpec?.exit?.forEach { hook -> guarded { hook(context) } }
        nextGeneration()
        timer?.let { running ->
            running.job?.cancel()
            if (running.spec.visible && frame != null) guarded { host.countdown(this, null) }
        }
        timer = null
        frame = null
        stateContext = null
        currentSpec = null
        guarded { context.scope.close() }
    }

    private fun finish() {
        if (ended) return
        ending = true
        try {
            leaveState()
            val context = gameContext()
            spec.onEnd.forEach { hook -> guarded { hook(context) } }
        } finally {
            releaseEveryone()
        }
    }

    private fun releaseEveryone() {
        ended = true
        roster.forEach { participant ->
            byId.remove(participant.id)
            participant.grace?.cancel()
            guarded { host.released(this, participant, LeaveReason.GAME_ENDED) }
            games.release(participant.id, this)
            guarded { participant.scope.close() }
        }
        roster = emptyList()
        guarded { scope.close() }
    }

    private class RunningTimer<S : Any>(val spec: TimerSpec<S>, val context: GameContext<S, S>) {
        var remaining = spec.ticks
        var held = false
        var done = false
        var job: Job? = null
    }

    private fun startTimer(timerSpec: TimerSpec<S>, context: GameContext<S, S>, generation: Long) {
        val running = RunningTimer(timerSpec, context)
        timer = running
        checkMinimum()
        if (running.done) return
        running.job = context.scope.repeating(1) {
            runIfCurrent(generation) { step(running) }
        }
    }

    private fun step(running: RunningTimer<S>) {
        if (timer !== running || running.held || running.done) return
        running.remaining--
        if (running.remaining > 0) {
            publish(running)
            return
        }
        running.done = true
        running.job?.cancel()
        if (running.spec.visible) guarded { host.countdown(this, null) }
        frame = null
        guarded { running.spec.then(running.context) }
    }

    private fun publish(running: RunningTimer<S>) {
        val minimum = running.spec.minPlayers ?: spec.minPlayers
        val needed = if (running.spec.belowMinimum is BelowMinimum.Continue) 0 else (minimum - connectedPlayers()).coerceAtLeast(0)
        val next = CountdownFrame(running.spec.label, running.remaining, running.spec.ticks, running.held, needed)
        val last = frame
        frame = next
        val changed = last == null || last.seconds != next.seconds || last.paused != next.paused || last.playersNeeded != next.playersNeeded
        if (running.spec.visible && changed) guarded { host.countdown(this, next) }
    }

    private fun checkMinimum() {
        val running = timer ?: return
        if (running.done) return
        val rule = running.spec.belowMinimum
        val minimum = running.spec.minPlayers ?: spec.minPlayers
        val enough = rule is BelowMinimum.Continue || connectedPlayers() >= minimum
        when {
            !enough && !running.held && rule is BelowMinimum.Cancel -> {
                running.done = true
                running.job?.cancel()
                if (running.spec.visible) guarded { host.countdown(this, null) }
                frame = null
                val generation = generation
                later { if (this.generation == generation) enter(rule.to) }
                return
            }

            !enough && !running.held -> {
                running.held = true
                if (rule is BelowMinimum.Restart) running.remaining = running.spec.ticks
            }

            enough && running.held -> running.held = false
        }
        publish(running)
    }

    private fun connectedPlayers(): Int = roster.count { it.isPlaying && it.isConnected }

    private fun hasTeamRoom(): Boolean {
        val rules = spec.teams ?: return true
        if (rules.assignment != TeamAssignment.ON_JOIN) return true
        return TeamBalancer.smallest(teams.map { it.players.size }, rules.maxPerTeam) != null
    }

    private fun unbalancedBy(participant: GameParticipant, chosen: GameTeam, maxImbalance: Int): Boolean {
        val sizes = teams.associateWith { team -> team.players.size }.toMutableMap()
        participant.team?.let { sizes[it] = (sizes[it] ?: 1) - 1 }
        sizes[chosen] = (sizes[chosen] ?: 0) + 1
        val smallest = sizes.filterKeys { it !== chosen }.values.minOrNull() ?: return false
        return (sizes[chosen] ?: 0) - smallest > maxImbalance
    }

    override fun toString(): String = "Game($name in $current${if (ended) ", ended" else ""})"
}

internal fun admissionRules(spec: GameSpec<*>, game: String, member: GameMember): GameRefused? {
    val permission = spec.permission
    if (permission != null && !member.hasPermission(permission)) {
        return GameRefused(game, member.name, GameRefused.Reason.NOT_PERMITTED, "they lack the permission $permission")
    }
    return spec.admit?.invoke(member)?.let { GameRefused(game, member.name, GameRefused.Reason.NOT_PERMITTED, it) }
}
