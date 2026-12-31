import 'dart:async';

import 'package:abs_wear/app/continue_tile.dart';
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

  static Future<bool> _control(Map<Object?, Object?> args) async {
    try {
      final command = args['command'];
      final id = args['id'] as String?;
      final episode = args['episodeId'] as String?;
      final shelf = args['shelf'] as String?;
      if (id == null || id.isEmpty || shelf == null ||
          !const {'play', 'pause', 'previous', 'next'}.contains(command)) {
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
          // Tile arrows mean the actual previous/next chapter.
          final index = active.chapterIndexAt(active.bookPosition);
          if (index > 0) {
            await active.seekToBookTime(active.chapters[index - 1].start);
          } else {
            await active.seekToBookTime(0);
          }
        case 'next':
          await active.seekToNextChapter();
      }
      await ContinueTile.showCurrent(
        TileBook(id: active.libraryItemId, episodeId: active.episodeId,
            title: active.bookTitle, author: active.bookAuthor),
        playing: active.player.playing,
      );
      return true;
    } on Object {
      // The tile can be tapped offline, after logout or during engine startup.
      return false;
    } finally {
      unawaited(ContinueTile.refresh());
    }
  }
}
