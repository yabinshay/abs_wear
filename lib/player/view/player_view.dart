import 'dart:async';

import 'package:abs_wear/ambient_mode/ambient_mode.dart';
import 'package:abs_wear/app/app_visibility.dart';
import 'package:abs_wear/l10n/l10n.dart';
import 'package:abs_wear/library/view/api_image.dart';
import 'package:abs_wear/player/components/scrolling_text.dart';
import 'package:abs_wear/player/components/time_left_widget.dart';
import 'package:abs_wear/player/darts/audio_player.dart';
import 'package:abs_wear/player/view/headphone_prompt.dart';
import 'package:flutter/material.dart';
import 'package:just_audio/just_audio.dart';

class PlayerViewPage extends StatelessWidget {
  const PlayerViewPage({required this.playerController, super.key});

  final AudioPlayerController playerController;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final controller = playerController;
    return AmbientPlayerGate(
      playerController: controller,
      // Rebuild when the session loads/reloads and as playback moves, so
      // the title and chapter show before playback starts.
      child: ListenableBuilder(
        listenable: controller,
        builder: (context, _) => !controller.isLoaded
            ? const _Loading()
            : PlaybackTicker(
                playing: controller.player.playerStateStream.map(
                  (state) => state.playing,
                ),
                changes: controller.player.playbackEventStream,
                builder: (context) => _content(context, theme),
              ),
      ),
    );
  }

  Widget _content(BuildContext context, ThemeData theme) {
    final controller = playerController;
    final progress = controller.duration > 0
        ? (controller.bookPosition / controller.duration).clamp(0.0, 1.0).toDouble()
        : 0.0;
    return Stack(
      fit: StackFit.expand,
      children: [
        if (controller.libraryItemId.isNotEmpty)
          Image(
            image: ResizeImage(ApiImage(
              '${controller.serverUrl}/api/items/${controller.libraryItemId}/cover?width=384',
              controller.token,
            ), width: 384),
            fit: BoxFit.cover,
            excludeFromSemantics: true,
            errorBuilder: (_, _, _) => const ColoredBox(color: Color(0xFF15171C)),
          ),
        const DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [Color(0x77000000), Color(0x88000000), Color(0xCC000000)],
            ),
          ),
        ),
        LayoutBuilder(
          builder: (context, constraints) {
            final center = constraints.maxHeight / 2;
            final progressWidth = (constraints.maxWidth * 0.32).clamp(48.0, 72.0).toDouble();
            return Stack(
              fit: StackFit.expand,
              children: [
                // Book metadata occupies the upper half without shifting the
                // main control. The play button stays at the display center.
                Positioned(
                  top: 0,
                  left: 0,
                  right: 0,
                  height: (center - 24).clamp(0.0, center).toDouble(),
                  child: Align(
                    alignment: const Alignment(0, 0.4),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 35, vertical: 2.5),
                          child: ScrollingText(
                            text: controller.bookTitle,
                            style: theme.textTheme.labelMedium!.copyWith(
                              fontWeight: FontWeight.w700, color: Colors.white,
                            ),
                          ),
                        ),
                        Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 30),
                          child: ScrollingText(
                            text: controller.chapterName,
                            style: theme.textTheme.labelSmall!,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
                Align(
                  alignment: Alignment.center,
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      SizedBox.square(
                        dimension: 48,
                        child: IconButton(
                          tooltip: context.l10n.previousChapter,
                          icon: const Icon(Icons.skip_previous),
                          onPressed: () => unawaited(controller.seekToPreviousChapter()),
                        ),
                      ),
                      SizedBox.square(
                        dimension: 48,
                        child: _PlayPauseButton(controller: controller),
                      ),
                      SizedBox.square(
                        dimension: 48,
                        child: IconButton(
                          tooltip: context.l10n.nextChapter,
                          icon: const Icon(Icons.skip_next),
                          onPressed: () => unawaited(controller.seekToNextChapter()),
                        ),
                      ),
                    ],
                  ),
                ),
                // Place progress and time between the two 10-second buttons.
                // All controls fit the lower chord even on a 192 dp watch,
                // while their hit areas stay clear of the main buttons.
                Positioned(
                  top: center + 24,
                  left: 0,
                  right: 0,
                  height: 48,
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      SizedBox.square(
                        dimension: 48,
                        child: IconButton(
                          tooltip: context.l10n.back10,
                          icon: const Icon(Icons.replay_10_rounded),
                          onPressed: () => unawaited(controller.seekRelative(-10)),
                        ),
                      ),
                      SizedBox(
                        width: progressWidth,
                        child: Column(
                          mainAxisAlignment: MainAxisAlignment.center,
                          children: [
                            LinearProgressIndicator(
                              value: progress,
                              minHeight: 3,
                              borderRadius: BorderRadius.circular(3),
                              backgroundColor: Colors.white24,
                              color: const Color(0xFFE4EAFF),
                            ),
                            const SizedBox(height: 4),
                            FittedBox(
                              fit: BoxFit.scaleDown,
                              child: TimeLeftWidget(
                                timeLeft: controller.timeLeft,
                                style: theme.textTheme.labelSmall!,
                              ),
                            ),
                          ],
                        ),
                      ),
                      SizedBox.square(
                        dimension: 48,
                        child: IconButton(
                          tooltip: context.l10n.forward10,
                          icon: const Icon(Icons.forward_10_rounded),
                          onPressed: () => unawaited(controller.seekRelative(10)),
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            );
          },
        ),
      ],
    );
  }
}

/// Shows [child], or [PlayerAmbientView] while ambient (unbuilding [child]).
class AmbientPlayerGate extends StatelessWidget {
  const AmbientPlayerGate({
    required this.playerController,
    required this.child,
    super.key,
  });

  final AudioPlayerController playerController;
  final Widget child;

  @override
  Widget build(BuildContext context) => ValueListenableBuilder<bool>(
    valueListenable: AmbientModeListener.instance,
    builder: (context, ambient, child) => ambient
        ? PlayerAmbientView(playerController: playerController)
        : child!,
    child: child,
  );
}

/// The always-on player layout, shown in ambient mode on every player page.
class PlayerAmbientView extends StatelessWidget {
  const PlayerAmbientView({required this.playerController, super.key});

  final AudioPlayerController playerController;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final ambient = AmbientModeListener.instance;
    return ListenableBuilder(
      listenable: playerController,
      builder: (context, _) => !playerController.isLoaded
          ? const _Loading()
          // Redraw only on the system's (minutely) updates.
          : ValueListenableBuilder<int>(
              valueListenable: ambient.updates,
              builder: (context, tick, _) =>
                  _content(theme, tick, ambient.burnInProtection),
            ),
    );
  }

  // No buttons, minutes only, shifted per update when burn-in matters.
  Widget _content(ThemeData theme, int tick, bool burnIn) {
    final controller = playerController;
    final shift = burnIn ? Offset((tick % 3 - 1) * 4, (tick % 2) * 4) : null;
    final content = Column(
      mainAxisAlignment: MainAxisAlignment.center,
      children: [
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 35),
          child: ScrollingText(
            text: controller.bookTitle,
            style: theme.textTheme.labelMedium!,
          ),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 30),
          child: ScrollingText(
            text: controller.chapterName,
            style: theme.textTheme.labelSmall!,
          ),
        ),
        const SizedBox(height: 12),
        TimeLeftWidget(
          timeLeft: controller.timeLeft,
          seconds: false,
          style: theme.textTheme.labelSmall!,
        ),
      ],
    );
    return shift == null
        ? content
        : Transform.translate(offset: shift, child: content);
  }
}

class _Loading extends StatelessWidget {
  const _Loading();

  @override
  Widget build(BuildContext context) => Center(
    child: CircularProgressIndicator(semanticsLabel: context.l10n.loading),
  );
}

/// Rebuilds [builder] once a second while [playing] is true and the app is
/// on screen, and on every [changes] event (play, pause, seek, track
/// change). Paused or hidden, it draws nothing new. The streams are read
/// once, when the widget is first built.
@visibleForTesting
class PlaybackTicker extends StatefulWidget {
  const PlaybackTicker({
    required this.playing,
    required this.changes,
    required this.builder,
    this.period = const Duration(seconds: 1),
    super.key,
  });

  final Stream<bool> playing;
  final Stream<Object?> changes;
  final WidgetBuilder builder;
  final Duration period;

  @override
  State<PlaybackTicker> createState() => _PlaybackTickerState();
}

class _PlaybackTickerState extends State<PlaybackTicker> {
  final AppVisibility _visibility = AppVisibility.instance;
  late final StreamSubscription<bool> _playingSub;
  late final StreamSubscription<Object?> _changesSub;
  Timer? _timer;
  bool _playing = false;

  @override
  void initState() {
    super.initState();
    _visibility
      ..ensureInitialized()
      ..addListener(_update);
    _playingSub = widget.playing.listen((playing) {
      _playing = playing;
      _update();
    });
    _changesSub = widget.changes.listen(
      (_) => _refresh(),
      onError: (Object _) {},
    );
  }

  void _refresh() {
    if (mounted) setState(() {});
  }

  void _update() {
    if (_playing && _visibility.value) {
      _timer ??= Timer.periodic(widget.period, (_) => _refresh());
    } else {
      _timer?.cancel();
      _timer = null;
    }
    _refresh();
  }

  @override
  void dispose() {
    _visibility.removeListener(_update);
    _timer?.cancel();
    unawaited(_playingSub.cancel());
    unawaited(_changesSub.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => widget.builder(context);
}

class _PlayPauseButton extends StatelessWidget {
  const _PlayPauseButton({required this.controller});

  final AudioPlayerController controller;

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<PlayerState>(
      stream: controller.player.playerStateStream,
      builder: (context, snapshot) {
        final state = snapshot.data;
        // Only the player's own state: playback stays controllable while a
        // download runs in the background.
        final busy =
            state?.processingState == ProcessingState.loading ||
            state?.processingState == ProcessingState.buffering;
        if (busy) {
          // Labeled, so a screen reader focused on the button doesn't
          // land on nothing while the audio loads.
          return SizedBox.square(
            dimension: 48,
            child: Padding(
              padding: const EdgeInsets.all(12),
              child: CircularProgressIndicator(
                strokeWidth: 2.5,
                semanticsLabel: context.l10n.loading,
              ),
            ),
          );
        }
        final playing = state?.playing ?? false;
        return IconButton.filled(
          style: IconButton.styleFrom(
            backgroundColor: const Color(0xFFE4EAFF),
            foregroundColor: const Color(0xFF131A27),
            minimumSize: const Size(48, 48),
          ),
          tooltip: playing ? context.l10n.pause : context.l10n.play,
          icon: Icon(playing ? Icons.pause : Icons.play_arrow),
          onPressed: () => unawaited(togglePlayChecked(context, controller)),
        );
      },
    );
  }
}
