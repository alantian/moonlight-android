package com.limelight.binding.input;

/**
 * Rumble for a left and a right Joy-Con played as one controller (both with the same controller number). Each half has one
 * motor, which Android drives from the host's low and high values in its own way, so a game that rumbles mostly one motor
 * shook only one hand. Each half instead gets the stronger of the two values on both motors: both vibrate whenever the game
 * rumbles. The same applies to a pair that the system merges into one device (Switchroot's joycond reports it as product
 * 0x2008, with one vibrator per half). A single Joy-Con and every other controller keep the host's values.
 */
final class JoyConRumble {
    static final int NINTENDO = 0x057e;
    static final int LEFT = 0x2006;
    static final int RIGHT = 0x2007;
    static final int COMBINED = 0x2008;

    private JoyConRumble() {}

    /** Both Joy-Con halves merged by the system into one input device. */
    static boolean isCombined(int vendorId, int productId) {
        return vendorId == NINTENDO && productId == COMBINED;
    }

    static boolean isLeft(int vendorId, int productId) {
        return vendorId == NINTENDO && productId == LEFT;
    }

    static boolean isRight(int vendorId, int productId) {
        return vendorId == NINTENDO && productId == RIGHT;
    }

    static boolean isHalf(int vendorId, int productId) {
        return isLeft(vendorId, productId) || isRight(vendorId, productId);
    }

    /** The stronger of the low and high motor values (unsigned 16-bit), for both motors of a pair's half. */
    static short stronger(short lowFreqMotor, short highFreqMotor) {
        return (short) Math.max(lowFreqMotor & 0xffff, highFreqMotor & 0xffff);
    }
}
