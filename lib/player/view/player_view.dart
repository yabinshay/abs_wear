import 'dart:async';

import 'package:abs_wear/ambient_mode/ambient_mode.dart';
import 'package:abs_wear/app/app_visibility.dart';
import 'package:abs_wear/app/continue_tile.dart';
import 'package:abs_wear/app/toast.dart';
import 'package:abs_wear/player/darts/tile_playback.dart';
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
        LayoutBuilder(builder: (context, box) {
          final unit = box.biggest.shortestSide / 480;
          final zh = Localizations.localeOf(context).languageCode == 'zh';
          final paused = controller.toggleWouldPlay;
          Widget band(double y, double height, Widget child) => Positioned(
            left: 0, right: 0, top: (y - height / 2) * unit,
            height: height * unit, child: Center(child: child),
          );
          Widget arrow(int step) {
            final forward = step > 0;
            return IconButton.filled(
              style: IconButton.styleFrom(backgroundColor: Colors.black45,
                  foregroundColor: Colors.white, padding: EdgeInsets.zero),
              tooltip: paused
                  ? (forward ? (zh ? '下一本' : 'Next book') : (zh ? '上一本' : 'Previous book'))
                  : (forward ? context.l10n.nextChapter : context.l10n.previousChapter),
              icon: Icon(forward ? Icons.skip_next : Icons.skip_previous),
              onLongPress: () => unawaited(controller.seekRelative(forward ? 10 : -10)),
              onPressed: () async {
                final ok = await TilePlayback.arrow(controller, step);
                if (!ok && context.mounted) {
                  await showToast(zh ? '暂无可切换的书籍' : 'No other book available');
                }
              },
            );
          }

          return Stack(children: [
            band(45, 54, _VolumeReadout(paused: paused)),
            band(96, 48, Padding(
              padding: EdgeInsets.symmetric(horizontal: 78 * unit),
              child: ScrollingText(text: controller.bookTitle,
                style: theme.textTheme.labelMedium!.copyWith(fontWeight: FontWeight.w700, color: Colors.white)),
            )),
            band(143, 40, Padding(
              padding: EdgeInsets.symmetric(horizontal: 56 * unit),
              child: ScrollingText(text: controller.chapterName, style: theme.textTheme.labelSmall!),
            )),
            band(240, 120, Row(mainAxisAlignment: MainAxisAlignment.center, children: [
              SizedBox.square(dimension: 48, child: arrow(-1)),
              SizedBox(width: 18 * unit),
              SizedBox.square(dimension: 120 * unit, child: Stack(
                fit: StackFit.expand, children: [
                  _PlayPauseButton(controller: controller),
                  IgnorePointer(child: Padding(padding: EdgeInsets.all(10 * unit),
                    child: CircularProgressIndicator(value: progress, color: Colors.white,
                      backgroundColor: Colors.white24, strokeCap: StrokeCap.round, strokeWidth: 7 * unit))),
                ],
              )),
              SizedBox(width: 18 * unit),
              SizedBox.square(dimension: 48, child: arrow(1)),
            ])),
            band(318, 36, FittedBox(fit: BoxFit.scaleDown, child: TimeLeftWidget(
                timeLeft: controller.timeLeft, style: theme.textTheme.labelSmall!))),
            band(373, 120, Row(crossAxisAlignment: CrossAxisAlignment.stretch, mainAxisAlignment: MainAxisAlignment.center, children: [
              for (final step in [-1, 0, 1])
                SizedBox(width: 48, child: IconButton(
                  padding: EdgeInsets.zero, iconSize: 47 * unit,
                  tooltip: step == 0 ? (zh ? '睡眠定时' : 'Sleep timer')
                      : step < 0 ? (zh ? '音量减' : 'Volume down') : (zh ? '音量加' : 'Volume up'),
                  icon: step != 0
                      ? Icon(step < 0 ? Icons.volume_down_rounded : Icons.volume_up_rounded)
                      : ValueListenableBuilder<Duration?>(
                          valueListenable: controller.sleepRemaining,
                          builder: (context, left, _) => left == null
                              ? const Icon(Icons.bedtime_rounded)
                              : FittedBox(child: Text('${(left.inSeconds / 60).ceil()}${zh ? "分" : "m"}',
                                  style: theme.textTheme.labelSmall)),
                        ),
                  onPressed: step == 0 ? controller.cycleSleepTimer
                      : () => unawaited(_VolumeReadout.adjust(step)),
                )),
            ])),
          ]);
        }),
      ],
    );
  }
}

class _VolumeReadout extends StatefulWidget {
  const _VolumeReadout({required this.paused});
  final bool paused;
  static final level = ValueNotifier<int?>(null);
  static Future<void> adjust(int step) async {
    try {
      level.value = await ContinueTile.channel.invokeMethod<int>('mediaVolume', {
        if (step != 0) 'command': step > 0 ? 'volume_up' : 'volume_down',
      });
    } on Object {
      level.value = null;
    }
  }

  @override
  State<_VolumeReadout> createState() => _VolumeReadoutState();
}

class _VolumeReadoutState extends State<_VolumeReadout> with WidgetsBindingObserver {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_VolumeReadout.adjust(0));
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) unawaited(_VolumeReadout.adjust(0));
  }
  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }
  @override
  Widget build(BuildContext context) => ValueListenableBuilder<int?>(
    valueListenable: _VolumeReadout.level,
    builder: (context, level, _) => Text([if (widget.paused) Localizations.localeOf(context).languageCode == 'zh' ? '换书' : 'Books', if (level != null) '♪ $level%'].join(' · '),
        style: Theme.of(context).textTheme.labelSmall),
  );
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
            backgroundColor: Colors.black54,
            foregroundColor: Colors.white,
            padding: EdgeInsets.zero,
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
