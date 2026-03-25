package land.ubermorgen.aec3.audioprocessing

/** Port of `audio_processing/channel_layout.rs`. */
enum class ChannelLayout(val value: Int) {
    None(0), Unsupported(1), Mono(2), Stereo(3),
    Layout2_1(4), Surround(5), Layout4_0(6), Layout2_2(7), Quad(8),
    Layout5_0(9), Layout5_1(10), Layout5_0Back(11), Layout5_1Back(12),
    Layout7_0(13), Layout7_1(14), Layout7_1Wide(15), StereoDownmix(16),
    Layout2Point1(17), Layout3_1(18), Layout4_1(19), Layout6_0(20),
    Layout6_0Front(21), Hexagonal(22), Layout6_1(23), Layout6_1Back(24),
    Layout6_1Front(25), Layout7_0Front(26), Layout7_1WideBack(27),
    Octagonal(28), Discrete(29), StereoAndKeyboardMic(30),
    Layout4_1QuadSide(31), Bitstream(32);

    fun channelCount(): Int = when (this) {
        None, Unsupported, Discrete, Bitstream -> 0
        Mono -> 1
        Stereo, StereoDownmix, Layout2Point1, StereoAndKeyboardMic, Layout4_1QuadSide -> 2
        Layout2_1, Layout3_1, Layout2_2 -> 3
        Surround, Layout4_0, Quad, Layout4_1, Layout6_0Front, Hexagonal -> 4
        Layout5_0, Layout5_1, Layout5_0Back, Layout5_1Back,
        Layout6_0, Layout6_1, Layout6_1Back, Layout6_1Front -> 6
        Layout7_0, Layout7_1, Layout7_1Wide, Layout7_0Front,
        Layout7_1WideBack, Octagonal -> 8
    }

    companion object {
        fun guessFromChannelCount(channels: Int): ChannelLayout = when (channels) {
            0 -> None
            1 -> Mono
            2 -> Stereo
            3 -> Layout2_1
            4 -> Quad
            5 -> Layout5_0
            6 -> Layout5_1
            7 -> Layout7_0
            else -> Layout7_1
        }
    }
}
