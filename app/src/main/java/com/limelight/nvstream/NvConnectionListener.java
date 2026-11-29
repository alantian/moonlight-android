package com.limelight.nvstream;

public interface NvConnectionListener {
    void stageStarting(String stage);
    void stageComplete(String stage);
    void stageFailed(String stage, int portFlags, int errorCode);
    
    void connectionStarted();
    void connectionTerminated(int errorCode);
    void connectionStatusUpdate(int connectionStatus);

    /**
     * Moonlight Qt's PyroWave packet-loss warning (moonlight-pyrowave
     * core/pyrowavepacketlosswarning.h) shows or hides. Called on the decoder thread, only when
     * it changes; {@code message} is the shared wording.
     */
    void pyroWavePacketLossWarning(boolean visible, String message);
    
    void displayMessage(String message);
    void displayTransientMessage(String message);

    // Non-fatal host warning attached to a successful launch/resume (code may be unknown)
    void displayClientWarning(String code, String message);

    void rumble(short controllerNumber, short lowFreqMotor, short highFreqMotor);
    void rumbleTriggers(short controllerNumber, short leftTrigger, short rightTrigger);

    void setHdrMode(boolean enabled, byte[] hdrMetadata);

    void setMotionEventState(short controllerNumber, byte motionType, short reportRateHz);

    void setControllerLED(short controllerNumber, byte r, byte g, byte b);

    /** A Steam Controller (2026) haptic output report to replay on the controller, id first. */
    void steamHaptic(short controllerNumber, byte[] report);

    /**
     * A Steam Controller (2026) settings write from the host's Steam: command 0x87 with
     * (id, lo, hi) triples, or 0x8E with none. The driver that owns the controller applies it.
     */
    void steamSettings(short controllerNumber, byte command, byte[] triples);

    /**
     * Controller haptic PCM from a Vibepollo/Vibeshine host (0x5601): {@code frames} 48 kHz
     * S16LE stereo actuator frames for a controller that advertised LI_CCAP_HAPTICS_PCM.
     * Called on the control receive thread every few ms; must not block. {@code pcm} is
     * reused after returning.
     */
    void controllerHaptics(short controllerNumber, byte[] pcm, int frames);

    /**
     * Controller speaker PCM from a Vibeshine host (0x5602): {@code frames} 48 kHz S16LE stereo
     * frames for the arrival that advertised LI_CCAP_PS_SPEAKER_PCM with {@code speakerOwner},
     * stream {@code generation}, packet {@code sequence}, {@code samplePosition} in frames and
     * {@code flags} (bit 0: discontinuity). Called on the control receive thread; must not
     * block. {@code pcm} is reused after returning.
     */
    void controllerSpeakerPcm(short controllerNumber, long speakerOwner, int generation, int sequence,
                              long samplePosition, int flags, byte[] pcm, int frames);
}
