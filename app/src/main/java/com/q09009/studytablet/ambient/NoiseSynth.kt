package com.q09009.studytablet.ambient

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Ambient sounds, all synthesized on the fly (no audio assets), so they loop forever without seams. */
enum class Ambient(val label: String, internal val gain: Float, internal val create: (Int) -> NoiseGen) {
    RAIN("빗소리", 0.9f, ::Rain),
    FIRE("모닥불", 0.7f, ::Fire),
    WAVES("파도", 1.1f, ::Waves),
    WIND("바람", 1.05f, ::Wind),
    WHITE("화이트 노이즈", 0.3f, ::White),
    PINK("핑크 노이즈", 0.6f, ::PinkNoise),
    BROWN("브라운 노이즈", 0.7f, ::BrownNoise),
}

/** Renders [n] stereo samples into [l] and [r], overwriting them. */
internal interface NoiseGen {
    fun render(l: FloatArray, r: FloatArray, n: Int)
}

/** Fast xorshift noise source. */
internal class Rng(seed: Long = System.nanoTime()) {
    private var s = (seed xor 0x5DEECE66DL) or 1L

    /** Uniform in [-1, 1). */
    fun next(): Float {
        s = s xor (s shl 13)
        s = s xor (s ushr 7)
        s = s xor (s shl 17)
        return (s ushr 40).toFloat() / 8388608f - 1f
    }

    /** Uniform in [0, 1). */
    fun unit(): Float = (next() + 1f) * 0.5f
}

internal class Lp(fc: Float, private val sr: Int) {
    private var a = coef(fc)
    private var y = 0f
    fun set(fc: Float) { a = coef(fc) }
    private fun coef(fc: Float) = (1.0 - exp(-2.0 * PI * fc / sr)).toFloat()
    fun p(x: Float): Float { y += a * (x - y); return y }
}

internal class Hp(fc: Float, sr: Int) {
    private val lp = Lp(fc, sr)
    fun p(x: Float): Float = x - lp.p(x)
}

/** Paul Kellet's pink noise filter. */
internal class Pink(private val rng: Rng) {
    private var b0 = 0f; private var b1 = 0f; private var b2 = 0f; private var b3 = 0f
    private var b4 = 0f; private var b5 = 0f; private var b6 = 0f

    fun next(): Float {
        val w = rng.next()
        b0 = 0.99886f * b0 + w * 0.0555179f
        b1 = 0.99332f * b1 + w * 0.0750759f
        b2 = 0.96900f * b2 + w * 0.1538520f
        b3 = 0.86650f * b3 + w * 0.3104856f
        b4 = 0.55000f * b4 + w * 0.5329522f
        b5 = -0.7616f * b5 - w * 0.0168980f
        val o = b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362f
        b6 = w * 0.115926f
        return o * 0.11f
    }
}

internal class Brown(private val rng: Rng) {
    private var b = 0f
    fun next(): Float {
        b = (b + 0.02f * rng.next()) / 1.02f
        return b * 3.5f
    }
}

/** Smooth random value in [0, 1] that wanders to a new target roughly every [period] seconds. */
internal class Drift(private val period: Float, private val sr: Int, private val rng: Rng) {
    private var from = rng.unit()
    private var to = rng.unit()
    private var len = nextLen()
    private var pos = 0

    private fun nextLen() = ((0.5f + rng.unit()) * period * sr).toInt().coerceAtLeast(1)

    fun next(): Float {
        if (++pos >= len) { pos = 0; from = to; to = rng.unit(); len = nextLen() }
        val k = (1.0 - cos(PI * pos / len)).toFloat() * 0.5f
        return from + (to - from) * k
    }
}

private fun seed2() = System.nanoTime() * 31 + 7

internal class White(@Suppress("UNUSED_PARAMETER") sr: Int) : NoiseGen {
    private val a = Rng(); private val b = Rng(seed2())
    override fun render(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) { l[i] = a.next() * 0.5f; r[i] = b.next() * 0.5f }
    }
}

internal class PinkNoise(@Suppress("UNUSED_PARAMETER") sr: Int) : NoiseGen {
    private val a = Pink(Rng()); private val b = Pink(Rng(seed2()))
    override fun render(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) { l[i] = a.next(); r[i] = b.next() }
    }
}

internal class BrownNoise(@Suppress("UNUSED_PARAMETER") sr: Int) : NoiseGen {
    private val a = Brown(Rng()); private val b = Brown(Rng(seed2()))
    override fun render(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) { l[i] = a.next(); r[i] = b.next() }
    }
}

/** Short filtered-noise ticks: raindrops hitting surfaces. */
private class Drops(private val sr: Int, private val rng: Rng, private val rate: Float) {
    private var env = 0f
    private var decay = 0f
    private val hp = Hp(1500f, sr)
    private val lp = Lp(6000f, sr)

    fun next(k: Float): Float {
        if (rng.unit() < rate * k / sr) {
            val u = rng.unit()
            env = maxOf(env, 0.15f + 0.85f * u * u * u)
            decay = exp(-1.0 / (sr * (0.003 + 0.02 * rng.unit()))).toFloat()
        }
        val o = lp.p(hp.p(rng.next() * env))
        env *= decay
        return o
    }
}

internal class Rain(sr: Int) : NoiseGen {
    private val rng = Rng()
    private val pinkL = Pink(rng); private val pinkR = Pink(Rng(seed2()))
    private val hpL = Hp(500f, sr); private val hpR = Hp(500f, sr)
    private val lpL = Lp(6000f, sr); private val lpR = Lp(6000f, sr)
    private val rumble = Brown(rng); private val rumbleLp = Lp(180f, sr)
    private val intensity = Drift(6f, sr, rng)
    private val dropL = Drops(sr, rng, 45f); private val dropR = Drops(sr, rng, 45f)

    override fun render(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val k = 0.75f + 0.5f * intensity.next()
            val rum = rumbleLp.p(rumble.next()) * 0.6f
            l[i] = lpL.p(hpL.p(pinkL.next())) * k * 0.9f + dropL.next(k) + rum
            r[i] = lpR.p(hpR.p(pinkR.next())) * k * 0.9f + dropR.next(k) + rum
        }
    }
}

internal class Fire(private val sr: Int) : NoiseGen {
    private val rng = Rng()
    private val brownL = Brown(rng); private val brownR = Brown(Rng(seed2()))
    private val roarL = Lp(350f, sr); private val roarR = Lp(350f, sr)
    private val hissL = Pink(rng); private val hissR = Pink(rng)
    private val hissHpL = Hp(2500f, sr); private val hissHpR = Hp(2500f, sr)
    private val flutter = Drift(0.35f, sr, rng)
    private val activity = Drift(2.5f, sr, rng)
    private var crackL = 0f; private var crackR = 0f; private var crackDecay = 0f
    private val crackHpL = Hp(1800f, sr); private val crackHpR = Hp(1800f, sr)
    private var popL = 0f; private var popR = 0f; private var popDecay = 0f
    private val popLpL = Lp(1200f, sr); private val popLpR = Lp(1200f, sr)

    override fun render(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val fl = 0.55f + 0.45f * flutter.next()
            val act = activity.next()
            if (rng.unit() < (1.5f + 30f * act * act * act) / sr) {
                val u = rng.unit()
                val amp = 0.25f + 0.75f * u * u
                val pan = rng.unit()
                crackL = maxOf(crackL, amp * sqrt(1f - pan))
                crackR = maxOf(crackR, amp * sqrt(pan))
                crackDecay = exp(-1.0 / (sr * (0.0004 + 0.0018 * rng.unit()))).toFloat()
            }
            if (rng.unit() < 0.35f / sr) {
                val amp = 0.5f + 0.5f * rng.unit()
                val pan = rng.unit()
                popL = amp * sqrt(1f - pan)
                popR = amp * sqrt(pan)
                popDecay = exp(-1.0 / (sr * (0.008 + 0.012 * rng.unit()))).toFloat()
            }
            l[i] = roarL.p(brownL.next()) * fl * 1.4f + hissHpL.p(hissL.next()) * 0.06f * fl +
                crackHpL.p(rng.next()) * crackL + popLpL.p(rng.next()) * popL
            r[i] = roarR.p(brownR.next()) * fl * 1.4f + hissHpR.p(hissR.next()) * 0.06f * fl +
                crackHpR.p(rng.next()) * crackR + popLpR.p(rng.next()) * popR
            crackL *= crackDecay; crackR *= crackDecay
            popL *= popDecay; popR *= popDecay
        }
    }
}

internal class Waves(sr: Int) : NoiseGen {
    private val rng = Rng()
    private val pinkL = Pink(rng); private val pinkR = Pink(Rng(seed2()))
    private val brownL = Brown(rng); private val brownR = Brown(Rng(seed2() * 3))
    private val lpL = Lp(500f, sr); private val lpR = Lp(500f, sr)
    private val sampleRate = sr
    private var len = nextLen()
    private var pos = 0
    private var peak = 0.8f
    private val offset = (sr * 0.35f).toInt()
    private var eL = 0f; private var eR = 0f

    private fun nextLen() = ((7f + 5f * rng.unit()) * sampleRate).toInt()

    private fun env(p: Float): Float =
        if (p < 0.3f) { val t = p / 0.3f; t * t * (3f - 2f * t) } else exp(-(p - 0.3f) * 5f)

    override fun render(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            if (++pos >= len) { pos = 0; len = nextLen(); peak = 0.6f + 0.4f * rng.unit() }
            if (pos and 31 == 0) {
                eL = env(pos.toFloat() / len) * peak
                eR = env((pos - offset).coerceAtLeast(0).toFloat() / len) * peak
                lpL.set(250f + 2500f * eL * eL)
                lpR.set(250f + 2500f * eR * eR)
            }
            l[i] = lpL.p(pinkL.next()) * (0.15f + 0.95f * eL) * 1.6f + brownL.next() * 0.25f
            r[i] = lpR.p(pinkR.next()) * (0.15f + 0.95f * eR) * 1.6f + brownR.next() * 0.25f
        }
    }
}

internal class Wind(sr: Int) : NoiseGen {
    private class Channel(private val sr: Int, rng: Rng) {
        private val pink = Pink(rng)
        // Updated every 32 samples, hence the reduced rate.
        private val center = Drift(4f, sr / 32, rng)
        private val gust = Drift(5f, sr / 32, rng)
        private var low = 0f; private var band = 0f; private var f = 0.05f; private var g = 0.5f
        private var count = 0

        fun next(): Float {
            if (count++ and 31 == 0) {
                f = (2.0 * sin(PI * (250f + 650f * center.next()) / sr)).toFloat()
                g = 0.25f + 0.75f * gust.next()
            }
            val x = pink.next()
            low += f * band
            val high = x - low - 0.35f * band
            band += f * high
            return band * g
        }
    }

    private val rng = Rng()
    private val left = Channel(sr, rng)
    private val right = Channel(sr, Rng(seed2()))
    private val rumble = Brown(rng)
    private val rumbleLp = Lp(150f, sr)

    override fun render(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val rum = rumbleLp.p(rumble.next()) * 0.5f
            l[i] = left.next() + rum
            r[i] = right.next() + rum
        }
    }
}
