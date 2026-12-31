import 'package:abs_wear/app/view/native_watch_keyboard.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('abs_wear/native_text');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('native editor returns full input, including Unicode', (tester) async {
    final controller = TextEditingController(text: 'r');
    addTearDown(controller.dispose);
    late BuildContext context;
    await tester.pumpWidget(MaterialApp(home: Builder(builder: (ctx) {
      context = ctx;
      return const SizedBox();
    })));
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'edit');
      expect(call.arguments['text'], 'r');
      expect(call.arguments['label'], 'Username');
      return 'root中文';
    });
    expect(await editNativeWatchText(context, controller, label: 'Username'), isTrue);
    expect(controller.text, 'root中文');
    expect(controller.selection.baseOffset, controller.text.length);
  });

  testWidgets('cancel preserves original value', (tester) async {
    final controller = TextEditingController(text: 'original');
    addTearDown(controller.dispose);
    late BuildContext context;
    await tester.pumpWidget(MaterialApp(home: Builder(builder: (ctx) {
      context = ctx;
      return const SizedBox();
    })));
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.arguments['kind'], 'password');
      return null;
    });
    expect(await editNativeWatchText(context, controller, label: 'Password', kind: 'password'), isFalse);
    expect(controller.text, 'original');
  });
}
