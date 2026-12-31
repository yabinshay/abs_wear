import 'dart:async';

import 'package:abs_wear/app/continue_tile.dart';
import 'package:abs_wear/library/data/library_api.dart';
import 'package:abs_wear/library/view/library_page.dart';
import 'package:abs_wear/player/darts/audio_player.dart';
import 'package:abs_wear/player/darts/now_playing.dart';
import 'package:abs_wear/player/darts/tile_playback.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../helpers/helpers.dart';

class _FakeController extends AudioPlayerController {
  _FakeController()
    : super(client: MockClient((_) async => http.Response('', 404)));

  final Completer<bool> setup = Completer<bool>();
  int closes = 0;
  final playing = StreamController<bool>.broadcast(sync: true);

  @override
  Stream<bool> get playingStream => playing.stream;

  @override
  Future<bool> setupPlayer(
    String libItemId,
    String srvUrl,
    String authToken, {
    String userName = '',
    String? episodeId,
  }) {
    libraryItemId = libItemId;
    serverUrl = srvUrl;
    bookTitle = 'Title $libItemId';
    bookAuthor = 'Author';
    return setup.future;
  }

  @override
  Future<void> close() {
    closes++;
    return super.close();
  }
}

class _TileController extends _FakeController {
  bool tilePlaying = false;
  double? lastSeek;
  int nextCalls = 0;

  @override
  bool get toggleWouldPlay => !tilePlaying;
  @override
  double get bookPosition => 15;
  @override
  Future<void> togglePlayPause() async {
    tilePlaying = !tilePlaying;
    playing.add(tilePlaying);
  }
  @override
  Future<void> seekToBookTime(double time) async { lastSeek = time; }
  @override
  Future<void> seekToNextChapter() async { nextCalls++; }
  @override
  Future<bool> setupPlayer(
    String libItemId, String srvUrl, String authToken, {
      String userName = '', String? episodeId,
    }
  ) {
    user = userName;
    this.episodeId = episodeId;
    chapters = const [
      BookChapter(start: 0, end: 10, title: 'One'),
      BookChapter(start: 10, end: 20, title: 'Two'),
    ];
    return super.setupPlayer(libItemId, srvUrl, authToken,
        userName: userName, episodeId: episodeId);
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  final made = <_FakeController>[];
  final nowPlaying = NowPlaying.instance;

  setUp(() {
    made.clear();
    nowPlaying.create = () {
      final controller = _FakeController();
      made.add(controller);
      return controller;
    };
  });

  tearDown(() async {
    await nowPlaying.stop();
    nowPlaying.create = AudioPlayerController.new;
  });

  ({AudioPlayerController controller, Future<bool> ready, bool created}) open(
    String item,
  ) => nowPlaying.open(
    libraryItemId: item,
    serverUrl: 'http://abs.test',
    token: 't',
    user: 'u',
  );

  test('the tile keeps the paused book and reports playback state', () async {
    final sent = <(Object?, Object?)?>[];
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          ..setMockMethodCallHandler(ContinueTile.channel, (call) async {
            if (call.method == 'current') {
              final args = call.arguments as Map<Object?, Object?>?;
              sent.add(args == null ? null : (args['title'], args['playing']));
            }
            return null;
          });
    addTearDown(
      () => messenger.setMockMethodCallHandler(ContinueTile.channel, null),
    );
    final first = open('li_1');
    made.single.setup.complete(true);
    await first.ready;
    expect(sent, [('Title li_1', false)]);

    made.single.playing.add(true);
    made.single.playing.add(false);
    made.single.playing.add(true);
    expect(sent, [
      ('Title li_1', false),
      ('Title li_1', true),
      ('Title li_1', false),
      ('Title li_1', true),
    ]);

    // Another book closes the first; the replacement remains visible paused.
    final second = open('li_2');
    expect(sent.last, isNull);
    made.last.setup.complete(true);
    await second.ready;
    expect(sent.last, ('Title li_2', false));
    made.last.playing.add(true);
    expect(sent.last, ('Title li_2', true));
    await nowPlaying.stop();
    expect(sent.last, isNull);
  });

  test('Tile commands control an open book without replacing it', () async {
    const server = 'http://abs.test';
    const user = 'u';
    final shelf = 'shelf_${'$server|$user'.hashCode}_library';
    SharedPreferences.setMockInitialValues({
      'token': 't', 'serverUrl': server, 'username': user,
      ContinueTile.shelfPref: shelf,
    });
    final controller = _TileController();
    nowPlaying.create = () => controller;
    final first = open('li_1');
    controller.setup.complete(true);
    await first.ready;
    controller.isLoaded = true;
    controller.duration = 20;
    final updates = <Map<Object?, Object?>>[];
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(ContinueTile.channel, (call) async {
      if (call.method == 'current' && call.arguments is Map) {
        updates.add(Map<Object?, Object?>.from(call.arguments as Map));
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(ContinueTile.channel, null));
    TilePlayback.initialize();
    Future<void> command(String command, {String id = 'li_1'}) =>
        simulatePlatformCall(TilePlayback.channel.name, 'control', {
          'command': command, 'id': id, 'episodeId': null, 'shelf': shelf,
        });
    await command('play');
    expect(controller.tilePlaying, isTrue);
    await command('previous');
    expect(controller.lastSeek, 0);
    await command('next');
    expect(controller.nextCalls, 1);
    await command('pause');
    expect(controller.tilePlaying, isFalse);
    await command('next');
    expect(controller.nextCalls, 1);
    expect(updates.last['progress'], 0.75);
    for (final minutes in [15, 30, 45, 60]) {
      await command('sleep');
      expect(controller.sleepRemaining.value, Duration(minutes: minutes));
      expect(updates.last['sleepMinutes'], minutes);
    }
    await command('sleep');
    expect(controller.sleepRemaining.value, isNull);
    expect(updates.last.containsKey('sleepMinutes'), isFalse);
    await command('sleep', id: 'stale_book');
    expect(controller.sleepRemaining.value, isNull);
    await command('play', id: 'stale_book');
    expect(controller.tilePlaying, isFalse);
    expect(nowPlaying.controller, same(controller));
  });

  test('paused shelf arrows wrap, and never reopen the only book', () {
    const a = ShelfBook(id: 'a', title: 'A', author: '');
    const b = ShelfBook(id: 'b', title: 'B', author: '');
    expect(TilePlayback.neighbor([a, b], 'a', null, -1), b);
    expect(TilePlayback.neighbor([a, b], 'b', null, 1), a);
    expect(TilePlayback.neighbor([a], 'a', null, 1), isNull);
    expect(TilePlayback.neighbor([], 'a', null, 1), isNull);
  });

  test('opening the playing book again attaches to it', () async {
    final first = open('li_1');
    made.single.setup.complete(true);
    expect(await first.ready, isTrue);

    final again = open('li_1');
    expect(again.created, isFalse);
    expect(again.controller, same(first.controller));
    expect(await again.ready, isTrue);
    expect(made, hasLength(1));
    expect(made.single.closes, 0);
    expect(nowPlaying.controller, same(first.controller));
  });

  test('another book replaces the playing one, closing it', () async {
    final first = open('li_1');
    made.first.setup.complete(true);
    await first.ready;

    final second = open('li_2');
    expect(second.created, isTrue);
    expect(made.first.closes, 1);
    expect(made.first.isOpen, isFalse);
    expect(nowPlaying.controller, same(second.controller));
    made.last.setup.complete(true);
    expect(await second.ready, isTrue);
  });

  test('a book replaced while starting reports not ready', () async {
    final first = open('li_1');
    open('li_2');
    made.first.setup.complete(false);
    expect(await first.ready, isFalse);
    expect(nowPlaying.controller, same(made.last));
  });

  test('a book that fails to start is let go', () async {
    var changes = 0;
    void listener() => changes++;
    nowPlaying.addListener(listener);
    addTearDown(() => nowPlaying.removeListener(listener));

    final opened = open('li_1');
    made.single.setup.complete(false);
    expect(await opened.ready, isFalse);
    expect(nowPlaying.controller, isNull);
    expect(made.single.closes, 1);
    expect(changes, 2);
  });

  test('stop closes the playing book', () async {
    final opened = open('li_1');
    made.single.setup.complete(true);
    await opened.ready;

    await nowPlaying.stop();
    expect(nowPlaying.controller, isNull);
    expect(made.single.closes, 1);
  });

  testWidgets('the now playing card names the book and opens it', (
    tester,
  ) async {
    final controller = _FakeController()
      ..bookTitle = 'Dune'
      ..isLoaded = true;
    var opened = 0;
    await tester.pumpApp(
      Scaffold(
        body: NowPlayingCard(controller: controller, onTap: () => opened++),
      ),
    );
    await tester.pump();

    expect(find.text('Dune'), findsOneWidget);
    expect(find.byTooltip('Play'), findsOneWidget);
    await tester.tap(find.text('Dune'));
    expect(opened, 1);
  });
}
