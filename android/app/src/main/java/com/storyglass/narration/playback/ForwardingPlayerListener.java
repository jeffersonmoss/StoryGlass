package com.storyglass.narration.playback;

import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Metadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.util.UnstableApi;
import java.util.List;

/** Explicitly forwards Java default callbacks; Kotlin interface delegation omits them. */
@UnstableApi
class ForwardingPlayerListener implements Player.Listener {
  protected final Player.Listener delegate;

  ForwardingPlayerListener(Player.Listener delegate) {
    this.delegate = delegate;
  }

  @Override public void onEvents(Player player, Player.Events events) { delegate.onEvents(player, events); }
  @Override public void onTimelineChanged(Timeline timeline, int reason) { delegate.onTimelineChanged(timeline, reason); }
  @Override public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) { delegate.onMediaItemTransition(mediaItem, reason); }
  @Override public void onTracksChanged(Tracks tracks) { delegate.onTracksChanged(tracks); }
  @Override public void onMediaMetadataChanged(MediaMetadata mediaMetadata) { delegate.onMediaMetadataChanged(mediaMetadata); }
  @Override public void onPlaylistMetadataChanged(MediaMetadata mediaMetadata) { delegate.onPlaylistMetadataChanged(mediaMetadata); }
  @Override public void onIsLoadingChanged(boolean isLoading) { delegate.onIsLoadingChanged(isLoading); }
  @Deprecated @Override public void onLoadingChanged(boolean isLoading) { delegate.onLoadingChanged(isLoading); }
  @Override public void onAvailableCommandsChanged(Player.Commands availableCommands) { delegate.onAvailableCommandsChanged(availableCommands); }
  @Override public void onTrackSelectionParametersChanged(TrackSelectionParameters parameters) { delegate.onTrackSelectionParametersChanged(parameters); }
  @Deprecated @Override public void onPlayerStateChanged(boolean playWhenReady, int playbackState) { delegate.onPlayerStateChanged(playWhenReady, playbackState); }
  @Override public void onPlaybackStateChanged(int playbackState) { delegate.onPlaybackStateChanged(playbackState); }
  @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) { delegate.onPlayWhenReadyChanged(playWhenReady, reason); }
  @Override public void onPlaybackSuppressionReasonChanged(int reason) { delegate.onPlaybackSuppressionReasonChanged(reason); }
  @Override public void onIsPlayingChanged(boolean isPlaying) { delegate.onIsPlayingChanged(isPlaying); }
  @Override public void onRepeatModeChanged(int repeatMode) { delegate.onRepeatModeChanged(repeatMode); }
  @Override public void onShuffleModeEnabledChanged(boolean shuffleModeEnabled) { delegate.onShuffleModeEnabledChanged(shuffleModeEnabled); }
  @Override public void onPlayerError(PlaybackException error) { delegate.onPlayerError(error); }
  @Override public void onPlayerErrorChanged(@Nullable PlaybackException error) { delegate.onPlayerErrorChanged(error); }
  @Deprecated @Override public void onPositionDiscontinuity(int reason) { delegate.onPositionDiscontinuity(reason); }
  @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) { delegate.onPositionDiscontinuity(oldPosition, newPosition, reason); }
  @Override public void onPlaybackParametersChanged(PlaybackParameters playbackParameters) { delegate.onPlaybackParametersChanged(playbackParameters); }
  @Override public void onSeekBackIncrementChanged(long seekBackIncrementMs) { delegate.onSeekBackIncrementChanged(seekBackIncrementMs); }
  @Override public void onSeekForwardIncrementChanged(long seekForwardIncrementMs) { delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs); }
  @Override public void onMaxSeekToPreviousPositionChanged(long maxSeekToPreviousPositionMs) { delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs); }
  @Override public void onAudioSessionIdChanged(int audioSessionId) { delegate.onAudioSessionIdChanged(audioSessionId); }
  @Override public void onAudioAttributesChanged(AudioAttributes audioAttributes) { delegate.onAudioAttributesChanged(audioAttributes); }
  @Override public void onVolumeChanged(float volume) { delegate.onVolumeChanged(volume); }
  @Override public void onSkipSilenceEnabledChanged(boolean skipSilenceEnabled) { delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled); }
  @Override public void onDeviceInfoChanged(DeviceInfo deviceInfo) { delegate.onDeviceInfoChanged(deviceInfo); }
  @Override public void onDeviceVolumeChanged(int volume, boolean muted) { delegate.onDeviceVolumeChanged(volume, muted); }
  @Override public void onVideoSizeChanged(VideoSize videoSize) { delegate.onVideoSizeChanged(videoSize); }
  @Override public void onSurfaceSizeChanged(int width, int height) { delegate.onSurfaceSizeChanged(width, height); }
  @Override public void onRenderedFirstFrame() { delegate.onRenderedFirstFrame(); }
  @Deprecated @Override public void onCues(List<Cue> cues) { delegate.onCues(cues); }
  @Override public void onCues(androidx.media3.common.text.CueGroup cueGroup) { delegate.onCues(cueGroup); }
  @Override public void onMetadata(Metadata metadata) { delegate.onMetadata(metadata); }
}
