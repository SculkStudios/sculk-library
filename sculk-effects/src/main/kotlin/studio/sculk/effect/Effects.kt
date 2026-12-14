package studio.sculk.effect

import org.bukkit.Location
import org.bukkit.entity.Player
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service

/**
 * Particles, sounds, screen effects and the locator bar for one plugin. Everything it
 * starts ends when its scope closes.
 *
 * Thread-safe: call it from any thread; every call returns at once. Work runs on the thread that owns
 * what it touches: an emitter or sound at a place on the region owning that place's chunk, one
 * following an entity on that entity's thread, a sound for one player on that player's. On Paper
 * all of these are the main thread. Starting anything after the scope closed throws
 * [IllegalStateException], since it would never run.
 */
@SculkExperimental
public interface Effects {
    /** The allowance every emitter here shares per player. */
    public val budget: VisualBudget

    /** The emitters started here that are still running. */
    public val emitters: Collection<Emitter>

    /** Screen effects per player, where the server has them. */
    public val postEffects: PostEffects

    /** Entities on the locator bar, where the server has it. */
    public val waypoints: Waypoints

    /**
     * Draws [spec] at [origin] for [viewers], starting on the next tick of the origin's owner, until
     * its duration ends, it is closed, a followed entity leaves the world or the scope closes. Each
     * frame goes to every viewer in range on the thread that owns them, thinned to their [budget].
     */
    public fun emit(spec: EmitterSpec, origin: Origin, viewers: Viewers = Viewers.Everyone): Emitter

    /** Plays [cue] to [player] alone, attached to them so it moves with them. Ends early if they leave. */
    public fun play(cue: SoundCue, player: Player): Playback

    /**
     * Plays [cue] at [origin] for [viewers]: each sound reaches the viewers who are within hearing
     * of the origin when it plays, as `SoundStep.audibleRange` measures it. Following an entity, the
     * sounds are attached to the entity and move with it.
     */
    public fun play(cue: SoundCue, origin: Origin, viewers: Viewers = Viewers.Everyone): Playback

    /** What [player] could still receive this tick from emitters here, in particles. */
    public fun remainingBudget(player: Player): Long

    /**
     * Launches a firework of [spec] from [at]: it rises for its power and bursts, as one a player sets
     * off. Spawned on the next tick of the region owning [at], and only if that chunk is loaded, so a
     * launch never loads one. It hurts no one: the damage of its burst is cancelled for every entity,
     * and it is never saved with the chunk. Running until it bursts or leaves the world; closing the
     * handle, or the scope closing, removes it if it has not burst yet.
     */
    public fun launch(spec: FireworkSpec, at: Location): EffectHandle

    /** Bursts a firework of [spec] at [at] on the next tick of the region owning it, without a flight; harmless as [launch] is. */
    public fun burst(spec: FireworkSpec, at: Location): EffectHandle
}

/** Something running that closing stops. Closing twice does nothing. */
@SculkExperimental
public interface EffectHandle : SculkHandle {
    /** False once it finished, was closed, lost its entity or its scope closed. */
    public val isRunning: Boolean
}

/** A running emitter. */
@SculkExperimental
public interface Emitter : EffectHandle {
    public val spec: EmitterSpec
    public val origin: Origin
    public val viewers: Viewers
}

/** A sound cue being played. */
@SculkExperimental
public interface Playback : EffectHandle {
    public val cue: SoundCue
}

/**
 * The [Effects] of [runtime]'s plugin: made on the first call, the same instance on every later one,
 * and closed with the runtime. Emitters share [budget] per player, [VisualBudget.DEFAULT] unless the
 * first call gave one; a later call naming a different one throws [IllegalStateException].
 */
@SculkExperimental
public fun Effects(runtime: PaperRuntime, budget: VisualBudget? = null): Effects {
    val effects = runtime.service(PaperEffects::class) {
        PaperEffects(runtime, runtime.scope, budget ?: VisualBudget.DEFAULT, EffectAdapters::postEffects, EffectAdapters::waypoints)
    }
    requireSameOption("Effects", "budget", budget, effects.budget)
    return effects
}
