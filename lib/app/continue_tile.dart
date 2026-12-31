import 'dart:async';
import 'dart:convert';

import 'package:abs_wear/library/data/library_api.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// A book the "Continue listening" tile asked to open.
class TileOpen {
  const TileOpen({required this.id, this.episodeId});

  final String id;
  final String? episodeId;
}

/// The playing book, as the tile shows it.
class TileBook {
  const TileBook({
    required this.id,
    required this.title,
    required this.author,
    this.episodeId,
  });

  final String id;
  final String? episodeId;
  final String title;
  final String author;
}

/// The watch tile (ContinueTileService), through MainActivity.
class ContinueTile {
  const ContinueTile._();

  static const channel = MethodChannel('continue_tile');

  static final _opens = StreamController<void>.broadcast();
  static bool _handling = false;

  /// Fires when a tile tap reaches the running app; [take] returns the book.
  static Stream<void> get opens {
    if (!_handling) {
      _handling = true;
      channel.setMethodCallHandler((call) async {
        if (call.method == 'open') _opens.add(null);
      });
    }
    return _opens.stream;
  }

  /// The book a tile tap asked for, once; null when there is none.
  static Future<TileOpen?> take() async {
    try {
      final open = await channel.invokeMapMethod<String, Object?>('take');
      final id = open?['id'];
      if (id is! String || id.isEmpty) return null;
      final episode = open?['episodeId'];
      return TileOpen(id: id, episodeId: episode is String ? episode : null);
    } on Exception {
      return null;
    }
  }

  /// Preference with the signed-in user's shelf key (read by the tile).
  static const shelfPref = 'tileShelf';

  /// Points the tile at the shelf saved under [cacheKey] and redraws it.
  static Future<void> showShelf(String cacheKey) async {
    try {
      final prefs = await SharedPreferences.getInstance();
      if (prefs.getString(shelfPref) != cacheKey) {
        await prefs.setString(shelfPref, cacheKey);
      }
    } on Object {
      // No preferences (tests): the tile keeps showing the app name.
    }
    unawaited(refresh());
  }

  /// Stops the tile showing any shelf (signed out) and redraws it.
  static Future<void> forgetShelf(SharedPreferences prefs) async {
    await prefs.remove(shelfPref);
    unawaited(refresh());
  }

  // Only download the current tile's small image, never block a shelf or
  // playback request. The native store is account scoped and size bounded.
  static final _artworkPending = <String>{};

  static Future<void> cacheArtwork({
    required String serverUrl,
    required String token,
    required String scope,
    required String id,
  }) async {
    final key = '$scope/$id';
    if (!_artworkPending.add(key)) return;
    try {
      final args = {'scope': scope, 'id': id};
      if (await channel.invokeMethod<bool>('hasArtwork', args) != false) {
        return;
      }
      for (final width in [320, 160]) {
      final response = await apiGet(
        '$serverUrl/api/items/${Uri.encodeComponent(id)}/cover?width=$width',
        token,
        accept: 'image/webp',
        cover: true,
      );
      if (response.statusCode == 200 &&
          response.bodyBytes.isNotEmpty &&
          response.bodyBytes.length <= 1024 * 1024) {
        final saved = await channel.invokeMethod<bool>('cacheArtwork', {
          ...args,
          'bytes': response.bodyBytes,
        });
        if (saved == true) return;
      }
      }
    } on Object {
      // Offline, missing artwork or a non-Wear test platform.
    } finally {
      _artworkPending.remove(key);
    }
  }

  // Obtain the selected shelf book's server progress without blocking the
  // library. Native capability probing avoids extra requests on other platforms.
  static Future<void> cacheShelfProgress({
    required String serverUrl, required String token, required String shelf,
    required String id, String? episodeId,
  }) async {
    try {
      if (await channel.invokeMethod<bool>('supportsProgress') != true) return;
      final path = [id, if (episodeId != null) episodeId]
          .map(Uri.encodeComponent).join('/');
      final response = await apiGet('$serverUrl/api/me/progress/$path', token);
      double? progress;
      if (response.statusCode == 200) {
        final json = jsonDecode(response.body) as Map<String, dynamic>;
        final ratio = json['progress'];
        if (ratio is num) {
          progress = ratio.toDouble();
        } else if (json['duration'] is num && json['currentTime'] is num) {
          final duration = (json['duration'] as num).toDouble();
          if (duration > 0) progress = (json['currentTime'] as num) / duration;
        }
      } else if (response.statusCode == 404) {
        progress = 0;
      }
      if (progress == null || !progress.isFinite) return;
      await channel.invokeMethod<void>('cacheProgress', {
        'shelf': shelf, 'id': id, 'episodeId': episodeId,
        'progress': progress.clamp(0.0, 1.0).toDouble(),
      });
    } on Object {
      // Offline or a server without media progress: retain the saved snapshot.
    }
  }

  static TileBook? _playing;

  /// Shows [book] as "Now playing", or the shelf again when null.
  static Future<void> showPlaying(TileBook? book) async {
    if (book == null && _playing == null) return;
    _playing = book;
    try {
      await channel.invokeMethod<void>(
        'playing',
        book == null
            ? null
            : {
                'id': book.id,
                'episodeId': book.episodeId,
                'title': book.title,
                'author': book.author,
              },
      );
    } on Exception {
      // No platform side (tests).
    }
  }

  /// Keep the open book on the tile when paused, with its real playback state.
  static Future<void> showCurrent(TileBook? book, {
    bool playing = false, double? progress, int? sleepMinutes, String? chapter,
  }) async {
    try {
      await channel.invokeMethod<void>(
        'current',
        book == null
            ? null
            : {
                'id': book.id,
                'episodeId': book.episodeId,
                'title': book.title,
                'author': book.author,
                'playing': playing,
                if (progress != null) 'progress': progress,
                if (sleepMinutes != null) 'sleepMinutes': sleepMinutes,
                if (chapter != null) 'chapter': chapter,
              },
      );
    } on Exception {
      // No platform side (tests).
    }
  }

  /// Asks the system to redraw the tile; fails silently (e.g. in tests).
  static Future<void> refresh() async {
    try {
      await channel.invokeMethod<void>('refresh');
    } on Exception {
      // No platform side (tests).
    }
  }
}
