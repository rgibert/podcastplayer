package ca.gibert.podcastplayer.ui.theme

import ca.gibert.podcastplayer.BuildConfig

/**
 * The "eink" build flavor, for E Ink Android readers such as the Xteink S4.
 *
 * E Ink panels are greyscale, refresh slowly and leave ghosting after animations,
 * so that build uses a black-and-white theme and skips ripples, colour fades and
 * slide transitions. Everything else behaves as in the standard build.
 */
object EInk {
    val enabled: Boolean = BuildConfig.EINK
}
