import 'package:abs_wear/player/darts/audio_player.dart';
import 'package:abs_wear/player/view/player_view.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../helpers/watch_screen.dart';

class _PlaybackController extends AudioPlayerController {
  _PlaybackController() {
    isLoaded = true;
    bookTitle = 'Test book';
    duration = 100;
    chapters = const [BookChapter(start: 0, end: 100, title: 'Chapter')];
  }

  int toggles = 0;

  @override
  Future<void> togglePlayPause() async {
    toggles++;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('audio_output');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  testWidgets('playback never prompts, before and after headset changes', (tester) async {
    useWatchScreen(tester);
    final controller = _PlaybackController();
    var headphones = false;
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      return call.method == 'hasHeadphones' ? headphones : null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    await tester.pumpWidget(watchApp(
      Scaffold(body: PlayerViewPage(playerController: controller)),
    ));
    await tester.pump();

    // Speaker, connected headset, then speaker again. Every tap reaches the
    // media controller without querying or opening any output-selection UI.
    for (final connected in [false, true, false, false]) {
      headphones = connected;
      final previous = controller.toggles;
      await tester.tap(find.byIcon(Icons.play_arrow));
      await tester.pump();
      expect(controller.toggles, previous + 1);
      expect(find.byType(AlertDialog), findsNothing);
      expect(calls, isEmpty);
    }
    await tester.pumpWidget(const SizedBox());
  });
}
