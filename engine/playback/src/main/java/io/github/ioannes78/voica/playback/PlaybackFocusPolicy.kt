package io.github.ioannes78.voica.playback

internal class PlaybackFocusPolicy(private val allowResumeOnGain: Boolean = true) {
    private var resumeEligible = false

    fun onTransientLoss(wasPlaying: Boolean) {
        resumeEligible = allowResumeOnGain && wasPlaying
    }

    fun cancelResume() {
        resumeEligible = false
    }

    fun consumeResumeOnGain(): Boolean {
        val shouldResume = resumeEligible
        resumeEligible = false
        return shouldResume
    }
}
