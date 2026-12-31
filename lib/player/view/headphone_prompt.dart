import 'package:abs_wear/player/darts/audio_player.dart';
import 'package:flutter/widgets.dart';

/// Start/pause media directly, just like the Tile and media notification.
/// Wear OS chooses the active media output (Bluetooth when connected,
/// otherwise the built-in speaker on supported watches). Never open a
/// Bluetooth picker or a speaker confirmation dialog automatically.
Future<void> togglePlayChecked(
  BuildContext context,
  AudioPlayerController controller,
) => controller.togglePlayPause();
