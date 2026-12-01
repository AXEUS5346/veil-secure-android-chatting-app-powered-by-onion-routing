package app.veil.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing

object Motion {

    const val Short1 = 50
    const val Short2 = 100
    const val Short3 = 150
    const val Short4 = 200
    const val Medium1 = 250
    const val Medium2 = 300
    const val Medium3 = 350
    const val Medium4 = 400
    const val Long1 = 450
    const val Long2 = 500
    const val Long3 = 550
    const val Long4 = 600

    val Linear = LinearEasing
    val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val StandardDecelerate = CubicBezierEasing(0f, 0f, 0f, 1f)
    val StandardAccelerate = CubicBezierEasing(0.3f, 0f, 1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.2f)
    val EmphasizedDecelerate = CubicBezierEasing(0.1f, 0.7f, 0.1f, 1f)
    val ExpressiveSpatial = CubicBezierEasing(0.38f, 1.21f, 0.22f, 1f)

    // Framework interpolators use the default factor of 2.0.
    val AndroidDecelerate: Easing = Easing { fraction ->
        val remaining = 1f - fraction
        1f - remaining * remaining
    }
    val AndroidAccelerate: Easing = Easing { fraction -> fraction * fraction }

    // Normalised segments of m3_sys_motion_easing_emphasized_path_data.
    val Emphasized: Easing = CompositeEasing

    private object CompositeEasing : Easing {
        private const val Break = 1f / 6f
        private const val FirstSpan = 1f - Break
        private const val FirstReach = 0.4f
        private const val SecondReach = 1f - FirstReach
        private val First = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
        private val Second = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

        override fun transform(fraction: Float): Float = when {
            fraction <= 0f -> 0f
            fraction >= 1f -> 1f
            fraction <= Break -> FirstReach * First.transform(fraction / Break)
            else -> FirstReach + SecondReach * Second.transform((fraction - Break) / FirstSpan)
        }
    }
}
