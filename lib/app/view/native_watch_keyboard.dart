import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// Samsung's full-screen Wear OS IME can stop refreshing Flutter's extracted
/// text after the first character (flutter/flutter#179077). Use a native
/// EditText on Android instead of Flutter's input connection.
bool get useNativeWatchKeyboard => Platform.isAndroid;

const _channel = MethodChannel('abs_wear/native_text');

/// Returns true only when the user confirms the native editor.
Future<bool> editNativeWatchText(
  BuildContext context,
  TextEditingController controller, {
  required String label,
  String kind = 'text',
}) async {
  String? value;
  try {
    value = await _channel.invokeMethod<String>('edit', {
      'text': controller.text,
      'label': label,
      'kind': kind,
    });
  } on PlatformException {
    return false;
  } on MissingPluginException {
    return false;
  }
  if (!context.mounted || value == null) return false;
  controller.value = TextEditingValue(
    text: value,
    selection: TextSelection.collapsed(offset: value.length),
  );
  return true;
}
