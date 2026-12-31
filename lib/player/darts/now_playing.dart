import 'dart:async';

import 'package:abs_wear/app/continue_tile.dart';
import 'package:abs_wear/player/darts/audio_player.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/scheduler.dart';

/// App-wide owner of the playing book's controller; pages attach and detach.
class NowPlaying extends ChangeNotifier {
  NowPlaying._();

  static final NowPlaying instance = NowPlaying._();

  /// Makes controllers; tests swap it for one with a fake client.
  @visibleForTesting
  AudioPlayerController Function() create = AudioPlayerController.new;

  AudioPlayerController? _controller;
  String? _key;
  Future<bool> _ready = Future.value(false);
  Timer? _syncTimer;
  StreamSubscription<bool>? _playingSub;
  TileBook? _tileBook;
  bool _tilePlaying = false;
  (bool, int?, int?, String?)? _lastTile;

  bool _notifyQueued = false;

  /// Opened from a page's initState: notify after the frame, not mid-build.
  @override
  void notifyListeners() {
    final scheduler = SchedulerBinding.instance;
    if (scheduler.schedulerPhase != SchedulerPhase.persistentCallbacks) {
      super.notifyListeners();
      return;
    }
    if (_notifyQueued) return;
    _notifyQueued = true;
    scheduler.addPostFrameCallback((_) {
      _notifyQueued = false;
      super.notifyListeners();
    });
  }

  /// The open book's controller, while loading or loaded.
  AudioPlayerController? get controller => _controller;
  Future<bool> get ready => _ready;

  /// Opens a book, attaching when it is already open; replaces another.
  ({AudioPlayerController controller, Future<bool> ready, bool created}) open({
    required String libraryItemId,
    required String serverUrl,
    required String token,
    required String user,
    String? episodeId,
  }) {
    // Not the token: a refreshed one still means the same login (see logout).
    final key = [serverUrl, user, libraryItemId, episodeId].join('|');
    final current = _controller;
    if (current != null && current.isOpen && _key == key) {
      return (controller: current, ready: _ready, created: false);
    }
    unawaited(_release());
    final controller = _controller = create();
    _key = key;
    _ready = _setup(
      controller,
      libraryItemId: libraryItemId,
      serverUrl: serverUrl,
      token: token,
      user: user,
      episodeId: episodeId,
    );
    notifyListeners();
    return (controller: controller, ready: _ready, created: true);
  }

  Future<bool> _setup(
    AudioPlayerController controller, {
    required String libraryItemId,
    required String serverUrl,
    required String token,
    required String user,
    String? episodeId,
  }) async {
    final ok = await controller.setupPlayer(
      libraryItemId,
      serverUrl,
      token,
      userName: user,
      episodeId: episodeId,
    );
    // Replaced or stopped meanwhile: that already closed it.
    if (_controller != controller) return false;
    if (!ok) {
      unawaited(_release());
      notifyListeners();
      return false;
    }
    // Saves each minute; posts every 10th while playing; reconnects offline.
    _syncTimer = Timer.periodic(
      const Duration(minutes: 1),
      (_) {
        unawaited(controller.periodicSync());
        refreshTile();
      },
    );
    unawaited(ContinueTile.cacheArtwork(
      serverUrl: serverUrl,
      token: token,
      scope: '$serverUrl|$user'.hashCode.toString(),
      id: libraryItemId,
    ));
    _tileBook = TileBook(
      id: controller.libraryItemId,
      episodeId: controller.episodeId,
      title: controller.bookTitle,
      author: controller.bookAuthor,
    );
    _tilePlaying = controller.player.playing;
    _lastTile = null;
    refreshTile();
    controller.addListener(refreshTile);
    controller.sleepRemaining.addListener(refreshTile);
    _playingSub = controller.playingStream.listen((playing) {
      _tilePlaying = playing;
      refreshTile();
    });
    notifyListeners();
    return true;
  }

  /// Coalesce updates: progress is rounded to 0.1%, timer to whole minutes.
  /// Publish on seeks, playback changes, timer changes and the existing
  /// one-minute sync tick rather than waking the watch every second.
  void refreshTile() {
    final controller = _controller;
    final book = _tileBook;
    if (controller == null || book == null) return;
    final duration = controller.duration;
    final position = controller.bookPosition;
    final progress = duration > 0 && duration.isFinite && position.isFinite
        ? (position / duration * 1000).clamp(0, 1000).round() : null;
    final left = controller.tileSleepRemaining;
    final sleep = left == null ? null : (left.inSeconds / 60).ceil().clamp(1, 60).toInt();
    final chapter = controller.isLoaded ? controller.chapterName : null;
    final state = (_tilePlaying, progress, sleep, chapter);
    if (_lastTile == state) return;
    _lastTile = state;
    unawaited(ContinueTile.showCurrent(book, playing: _tilePlaying,
      progress: progress == null ? null : progress / 1000,
      sleepMinutes: sleep, chapter: chapter));
  }

  /// Closes the open book (e.g. on logout), saving its final position.
  Future<void> stop() {
    if (_controller == null) return AudioPlayerController.lastClose;
    final closing = _release();
    notifyListeners();
    return closing;
  }

  Future<void> _release() {
    _syncTimer?.cancel();
    _syncTimer = null;
    if (_tileBook != null) {
      refreshTile();
      _controller?.removeListener(refreshTile);
      _controller?.sleepRemaining.removeListener(refreshTile);
      _tileBook = null;
      _lastTile = null;
    }
    if (_playingSub != null) {
      unawaited(_playingSub!.cancel());
      _playingSub = null;
      unawaited(ContinueTile.showCurrent(null));
    }
    final controller = _controller;
    _controller = null;
    _key = null;
    _ready = Future.value(false);
    // Chained in close(): the next book's session starts only after this.
    return controller?.close() ?? Future.value();
  }

  /// Completes once the open and last closed books saved their progress.
  static Future<void> settled() async {
    final controller = instance._controller;
    if (controller != null && controller.isLoaded) {
      // The library shows server progress: post now, not on the 10th tick.
      await controller
          .periodicSync(post: true)
          .timeout(const Duration(seconds: 25), onTimeout: () {});
    }
    await AudioPlayerController.lastClose;
  }
}
