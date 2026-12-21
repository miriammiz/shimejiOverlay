package com.shimeji.overlay

import android.content.res.AssetManager
import kotlin.random.Random

/** Una pose de animación. Todos los sprites originales miran a la IZQUIERDA (vx < 0 = izquierda). */
data class Pose(
    val path: String,
    val ticks: Int,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val ax: Int = 64,
    val ay: Int = 128
)

object Packs {

    fun build(am: AssetManager, pack: String): Map<String, List<Pose>> {
        val raw = if (pack == "3D") build3d(am) else build2d(am)
        val a = raw.filterValues { it.isNotEmpty() }.toMutableMap()
        val stand = a["stand"] ?: return emptyMap()
        for (k in listOf("idle", "walk", "sit", "sleep", "happy", "jump", "bounce", "climb", "ceiling")) {
            if (k !in a) a[k] = stand
        }
        if ("fall" !in a) a["fall"] = stand
        if ("drag" !in a) a["drag"] = a.getValue("fall")
        return a
    }

    private fun build2d(am: AssetManager): Map<String, List<Pose>> {
        val dir = "shimeji-2D"
        val have = (am.list(dir) ?: emptyArray()).toSet()
        fun p(name: String, ticks: Int, vx: Float = 0f, vy: Float = 0f, ay: Int = 128, ax: Int = 64): Pose? =
            if ("$name.png" in have) Pose("$dir/$name.png", ticks, vx, vy, ax, ay) else null

        val a = HashMap<String, List<Pose>>()
        a["stand"] = listOfNotNull(
            p("stand2", 60), p("air", 90), p("jump_2", 1), p("jump_3", 3),
            p("jump_2", 1), p("jump_1", 3), p("stand", 110), p("stand2", 10)
        )
        a["idle"] = listOfNotNull(
            p("stand2", 30), p("air", 16), p("jump_2", 1), p("jump_3", 3), p("jump_2", 1), p("jump_1", 3)
        ) + (1..9).mapNotNull { p("idle$it", 25) }
        a["walk"] = listOfNotNull(
            p("stand", 4, -2f), p("stand_walk1", 8, -2f), p("stand", 4, -2f), p("stand_walk2", 8, -2f)
        )
        a["sit"] = listOfNotNull(
            p("sit4", 30, ay = 116), p("sleep3", 60, ay = 116), p("sit1", 4, ay = 116),
            p("sit2", 6, ay = 116), p("sit3", 125, ay = 116), p("sit4", 10, ay = 116),
            p("sit3", 125, ay = 116), p("sit4", 10, ay = 116), p("sit2", 6, ay = 116),
            p("sit1", 4, ay = 116)
        )
        a["sleep"] = listOfNotNull(
            p("sleep1", 40, ay = 116), p("sleep2", 40, ay = 116), p("sleep3", 40, ay = 116)
        )
        a["happy"] = (1..12).mapNotNull { p("affection$it", 5) }
        a["fall"] = listOfNotNull(p("air", 50))
        a["jump"] = listOfNotNull(p("jump_1", 2), p("jump_2", 2), p("jump_3", 2))
        a["bounce"] = listOfNotNull(p("stand", 2), p("stand", 4))
        a["drag"] = listOfNotNull(
            p("air_swing_l", 5), p("air_swing_l", 5), p("air", 5),
            p("air_swing_r", 5), p("air_swing_r", 5), p("air", 5)
        )
        a["climb"] = listOfNotNull(
            p("climb", 16, ax = 60), p("climb2", 8, 0f, -1f, ax = 60),
            p("climb", 4, 0f, -2f, ax = 60), p("climb1", 8, 0f, -1f, ax = 60)
        )
        a["ceiling"] = listOfNotNull(
            p("climb_top", 16, ay = 48), p("climb_top3", 8, -1f, 0f, ay = 48),
            p("climb_top", 4, -2f, 0f, ay = 48), p("climb_top2", 8, -1f, 0f, ay = 48)
        )
        return a
    }

    private fun build3d(am: AssetManager): Map<String, List<Pose>> {
        val dir = "shimeji-3D"
        fun f(folder: String, ticks: Int, vx: Float = 0f, vy: Float = 0f, ay: Int = 128, ax: Int = 64): List<Pose> =
            (am.list("$dir/$folder") ?: emptyArray())
                .filter { it.endsWith(".png") }
                .sorted()
                .map { Pose("$dir/$folder/$it", ticks, vx, vy, ax, ay) }

        val a = HashMap<String, List<Pose>>()
        a["stand"] = f("idle", 2)
        a["idle"] = f("idle", 2)
        a["walk"] = f("walk", 2, vx = -2f)
        a["sit"] = f("sit", 2)
        a["sleep"] = f("sleep1", 3)
        a["happy"] = f("happy", 2)
        a["fall"] = f("fall", 1)
        a["jump"] = f("jump", 1)
        a["bounce"] = f("bounce", 2)
        a["drag"] = f("grab", 4).ifEmpty { f("fall", 1) }
        a["climb"] = f("climb", 2, vy = -2f, ax = 60)
        a["ceiling"] = f("climb-t", 2, vx = -2f, ay = 48)
        return a
    }
}

/**
 * Cerebro del shimeji (máquina de estados). Trabaja en píxeles de pantalla:
 * [f] = píxeles de pantalla por píxel de sprite original (128 px).
 * 1 tick = 40 ms (25 por segundo, igual que Shimeji-ee).
 * (x, y) = punto de los pies (centro-abajo del sprite).
 */
class ShimejiBrain(private val anims: Map<String, List<Pose>>, private val f: Float) {

    companion object {
        const val SPEED = 1.5f
        const val GRAV = 1.2f
        private val TIMERS = mapOf(
            "stand" to (80..200), "idle" to (100..220), "walk" to (100..350),
            "sit" to (200..500), "sleep" to (400..900),
            "climb" to (300..900), "ceiling" to (100..300)
        )
    }

    val size = 128f * f
    var state = "fall"
        private set
    var dir = -1          // -1 izquierda (sprite original), 1 derecha
        private set
    private var side = -1 // pared a la que está agarrado

    private var screenW = 1080f
    private var screenH = 1920f
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var thenClimb = false

    private var anim: List<Pose> = anims.getValue("stand")
    private var pi = 0
    private var pt = 0
    private var timer = 0

    fun setScreen(w: Float, h: Float) {
        screenW = w
        screenH = h
        if (x > w) x = w - size / 2
    }

    /** Aparece cayendo desde arriba, en una posición horizontal aleatoria. */
    fun reset() {
        x = screenW * (0.2f + 0.6f * Random.nextFloat())
        y = size * 0.5f
        vx = 0f
        vy = 0f
        setState("fall")
    }

    fun pose(): Pose = anim[pi]

    fun flip(): Boolean = if (state == "climb") side == 1 else dir == 1

    fun left(p: Pose): Float = when (state) {
        "climb" -> if (side == -1) 0f else screenW - size
        "ceiling" -> x - 64f * f
        else -> x - (if (flip()) 128 - p.ax else p.ax) * f
    }

    fun top(p: Pose): Float = if (state == "ceiling") 0f else y - p.ay * f

    // ---------- estados ----------
    private fun setState(s: String) {
        state = s
        anim = anims[s] ?: anims.getValue("stand")
        pi = 0
        pt = 0
        val range = TIMERS[s]
        timer = when {
            range != null -> range.random()
            s == "bounce" || s == "happy" || s == "jump" -> anim.sumOf { it.ticks }
            else -> 0
        }
    }

    private fun advance() {
        pt++
        if (pt >= anim[pi].ticks) {
            pt = 0
            pi = (pi + 1) % anim.size
        }
    }

    private fun release(nvx: Float, nvy: Float) {
        vx = nvx
        vy = nvy
        setState("fall")
    }

    private fun startClimb(s: Int) {
        side = s
        dir = s
        thenClimb = false
        setState("climb")
    }

    private fun choose() {
        val nearWall = minOf(x, screenW - x) < 220f * f
        val opts = mutableListOf("stand" to 25, "walk" to 40, "idle" to 15, "sit" to 12, "sleep" to 4, "jump" to 8)
        if (nearWall) opts.add("climb" to 8)
        var r = Random.nextFloat() * opts.sumOf { it.second }
        var pick = "stand"
        for ((name, w) in opts) {
            r -= w
            if (r <= 0f) {
                pick = name
                break
            }
        }
        thenClimb = false
        when (pick) {
            "walk" -> {
                dir = if (Random.nextBoolean()) -1 else 1
                setState("walk")
            }
            "climb" -> {
                dir = if (x < screenW / 2) -1 else 1
                thenClimb = true
                setState("walk")
            }
            "jump" -> {
                dir = if (Random.nextBoolean()) -1 else 1
                setState("jump")
            }
            else -> setState(pick)
        }
    }

    // ---------- interacción ----------
    fun beginDrag() = setState("drag")

    fun dragTo(px: Float, py: Float) {
        if (px < x - 2f) dir = -1 else if (px > x + 2f) dir = 1
        x = px
        y = py + 100f * f
    }

    fun endDrag(nvx: Float, nvy: Float) = release(nvx, nvy)

    fun tap() {
        if (state == "stand" || state == "idle" || state == "sit" || state == "sleep" || state == "walk") {
            setState("happy")
        }
    }

    // ---------- simulación (1 tick = 40 ms) ----------
    fun tick() {
        if (state == "drag") {
            advance()
            return
        }
        val p = pose()
        advance()
        val hw = 64f * f

        when (state) {
            "stand", "idle", "sit", "sleep" -> {
                timer--
                if (timer <= 0) choose()
            }
            "bounce", "happy" -> {
                timer--
                if (timer <= 0) setState("stand")
            }
            "jump" -> {
                timer--
                if (timer <= 0) {
                    release(dir * (3f + 4f * Random.nextFloat()) * SPEED * f, -14f * f)
                }
            }
            "walk" -> {
                x += -dir * p.vx * SPEED * f
                var hit = 0
                if (x - hw <= 0f) {
                    x = hw
                    hit = -1
                } else if (x + hw >= screenW) {
                    x = screenW - hw
                    hit = 1
                }
                if (hit != 0 && hit == dir) {
                    if (thenClimb || Random.nextFloat() < 0.3f) startClimb(hit) else dir = -dir
                }
                timer--
                if (timer <= 0 && state == "walk") choose()
            }
            "climb" -> {
                y += p.vy * SPEED * f
                timer--
                if (y - size <= 0f) {
                    y = size
                    if (Random.nextFloat() < 0.6f) {
                        dir = -side
                        setState("ceiling")
                    } else {
                        release(-side * 2f * f, 0f)
                    }
                } else if (timer <= 0) {
                    release(-side * 2f * f, 0f)
                }
            }
            "ceiling" -> {
                x += -dir * p.vx * SPEED * f
                timer--
                if ((x - hw <= 0f && dir == -1) || (x + hw >= screenW && dir == 1) || timer <= 0) {
                    release(0f, 0f)
                }
            }
            "fall" -> {
                vy = minOf(vy + GRAV * f, 30f * f)
                vx *= 0.98f
                x += vx
                y += vy
                if (vy < 0f && y - size < 0f) {
                    y = size
                    vy = 0f
                }
                if (x - hw < 0f || x + hw > screenW) {
                    val s = if (x - hw < 0f) -1 else 1
                    x = if (s == -1) hw else screenW - hw
                    if (vx * s > 0f && vy > 0f && Random.nextFloat() < 0.5f) {
                        startClimb(s)
                        return
                    }
                    vx = -vx * 0.5f
                }
                if (y >= screenH) {
                    y = screenH
                    val heavy = vy > 9f * f
                    vx = 0f
                    vy = 0f
                    setState(if (heavy) "bounce" else "stand")
                }
            }
        }
    }
}
