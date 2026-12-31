import 'dart:async';

import 'package:abs_wear/app/continue_tile.dart';
import 'package:abs_wear/library/data/json_cache.dart';
import 'package:abs_wear/library/data/library_api.dart';
import 'package:abs_wear/player/darts/audio_player.dart';
import 'package:abs_wear/login/data/auth_session.dart';
import 'package:abs_wear/player/darts/now_playing.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Handles real Tile commands on the same engine as the background player.
/// No Activity, navigation or dialog is needed.
abstract final class TilePlayback {
  static const channel = MethodChannel('continue_tile_control');
  static Future<void> _tail = Future<void>.value();

  static void initialize() {
    channel.setMethodCallHandler((call) {
      if (call.method != 'control') return Future<Object?>.value();
      final args = Map<Object?, Object?>.from(call.arguments as Map);
      final result = _tail.then((_) => _control(args));
      _tail = result.then<void>((_) {}, onError: (Object _) {});
      return result;
    });
  }

  static ShelfBook? neighbor(List<ShelfBook> books, String id, String? episode, int step) {
    final i = books.indexWhere((b) => b.id == id && b.episodeId == episode);
    if (books.isEmpty || (i >= 0 && books.length == 1)) return null;
    return books[i < 0 ? (step > 0 ? 0 : books.length - 1) : (i + step) % books.length];
  }

  static Future<bool> arrow(AudioPlayerController active, int step) async {
    if (!active.toggleWouldPlay) {
      if (step > 0) {
        await active.seekToNextChapter();
      } else {
        final index = active.chapterIndexAt(active.bookPosition);
        await active.seekToBookTime(index > 0 ? active.chapters[index - 1].start : 0);
      }
      return true;
    }
    final prefs = await SharedPreferences.getInstance();
    final shelf = prefs.getString(ContinueTile.shelfPref);
    final server = active.serverUrl;
    final user = active.user;
    if (shelf == null || !shelf.startsWith('shelf_${'$server|$user'.hashCode}_')) return false;
    final rows = await JsonCache.read(shelf);
    if (rows is! List) return false;
    final books = rows.whereType<Map<String, dynamic>>()
        .where((row) => row['i'] is String && row['i'] != '')
        .map(ShelfBook.fromCache).toList();
    final book = neighbor(books, active.libraryItemId, active.episodeId, step);
    final owner = NowPlaying.instance;
    final token = prefs.getString(AuthSession.accessKey);
    if (book == null || owner.controller != active || !active.toggleWouldPlay ||
        prefs.getString(ContinueTile.shelfPref) != shelf || token == null || token.isEmpty) return false;
    final opened = owner.open(libraryItemId: book.id, episodeId: book.episodeId,
        serverUrl: server, user: user, token: token);
    return await opened.ready && owner.controller == opened.controller;
  }

  static Future<bool> _control(Map<Object?, Object?> args) async {
    try {
      final command = args['command'];
      final id = args['id'] as String?;
      final episode = args['episodeId'] as String?;
      final shelf = args['shelf'] as String?;
      if (id == null || id.isEmpty || shelf == null ||
          !const {'play', 'pause', 'previous', 'next', 'sleep'}.contains(command)) {
        return false;
      }
      final prefs = await SharedPreferences.getInstance();
      final token = prefs.getString(AuthSession.accessKey);
      final server = prefs.getString('serverUrl');
      final user = prefs.getString('username') ?? '';
      if (token == null || token.isEmpty || server == null ||
          server.isEmpty || prefs.getString(ContinueTile.shelfPref) != shelf ||
          !shelf.startsWith('shelf_${'$server|$user'.hashCode}_')) {
        return false;
      }

      final owner = NowPlaying.instance;
      var controller = owner.controller;
      final same = controller != null &&
          controller.libraryItemId == id && controller.episodeId == episode &&
          controller.serverUrl == server && controller.user == user;
      if (command == 'pause' && !same) return false;
      if (controller != null && !same) return false; // Stale tile, not a book switch.
      if (controller == null || !controller.isLoaded) {
        if (AuthSession.instance.accessToken.isEmpty) {
          AuthSession.instance.start(server, token,
              prefs.getString(AuthSession.refreshKey));
        }
        final opened = owner.open(
          libraryItemId: id, serverUrl: server, token: token,
          user: user, episodeId: episode,
        );
        if (!await opened.ready || owner.controller != opened.controller) {
          return false;
        }
        controller = opened.controller;
      }
      final active = controller;
      if (owner.controller != active || !active.isLoaded ||
          prefs.getString(ContinueTile.shelfPref) != shelf ||
          prefs.getString(AuthSession.accessKey) == null) return false;
      switch (command) {
        case 'play':
          if (active.toggleWouldPlay) await active.togglePlayPause();
        case 'pause':
          if (!active.toggleWouldPlay) await active.togglePlayPause();
        case 'previous':
        case 'next':
          return await arrow(active, command == 'next' ? 1 : -1);
        case 'sleep':
          active.cycleSleepTimer();
      }
      owner.refreshTile();
      return true;
    } on Object {
      // The tile can be tapped offline, after logout or during engine startup.
      return false;
    } finally {
      unawaited(ContinueTile.refresh());
    }
  }
}
