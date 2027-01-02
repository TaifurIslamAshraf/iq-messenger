package com.iqsocial.iq_message.data.call;

import android.util.Log;

import io.livekit.android.room.track.LocalVideoTrack;
import io.livekit.android.webrtc.peerconnection.RTCThreadToken;
import io.livekit.android.webrtc.peerconnection.RTCThreadUtilsKt;
import livekit.org.webrtc.RtpParameters;
import livekit.org.webrtc.RtpSender;

/**
 * Moves the bitrate ceiling of a camera track that is already being sent.
 *
 * <p>Nothing is restarted or published again: the encoder is told a new maximum and the
 * picture goes on. Only the maximum is touched - not the scale, the frame rate or the
 * degradation preference - so WebRTC goes on adapting below it exactly as it did.
 *
 * <p>Java, because LiveKit keeps the track's sender {@code internal} to Kotlin. That makes
 * this the one place an SDK update could break, so anything at all going wrong here leaves
 * the picture as it was, and never the call.
 */
final class HdVideoSender {

    private static final String TAG = "HdVideoSender";

    /** The sender is checked when it is used; there is no peer connection to ask about here. */
    private static final RTCThreadToken ALIVE = () -> false;

    private HdVideoSender() {}

    /**
     * Returns at once. Done on WebRTC's own thread, the one that closes the connection, so
     * a call ending meanwhile cannot take the sender away half way through.
     */
    static void setMaxBitrate(LocalVideoTrack track, int bitsPerSecond) {
        if (track == null || bitsPerSecond <= 0) return;
        try {
            RTCThreadUtilsKt.executeOnRTCThread(ALIVE, () -> {
                apply(track, bitsPerSecond);
                return null;
            });
        } catch (Throwable t) {
            Log.w(TAG, "Could not reach the video sender; the picture stays as it is", t);
        }
    }

    private static void apply(LocalVideoTrack track, int bitsPerSecond) {
        try {
            RtpSender sender = track.getSender$livekit_android_sdk_release();
            if (sender == null) return;
            RtpParameters parameters = sender.getParameters();
            // One layer is what a call between two sends. Anything else is not ours to set.
            if (parameters == null || parameters.encodings == null
                    || parameters.encodings.size() != 1) return;
            RtpParameters.Encoding encoding = parameters.encodings.get(0);
            if (encoding == null) return;
            Integer now = encoding.maxBitrateBps;
            if (now != null && now == bitsPerSecond) return;
            encoding.maxBitrateBps = bitsPerSecond;
            boolean taken = sender.setParameters(parameters);
            Log.i(TAG, "Video ceiling " + now + " -> " + bitsPerSecond + " taken=" + taken);
        } catch (Throwable t) {
            Log.w(TAG, "Could not change the video ceiling; the picture stays as it is", t);
        }
    }
}
