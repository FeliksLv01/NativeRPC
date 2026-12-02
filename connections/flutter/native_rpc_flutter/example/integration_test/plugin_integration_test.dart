import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

import 'package:native_rpc_flutter/native_rpc_flutter.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('counter RPC increment and reset round-trip', (WidgetTester tester) async {
    await NativeRPC.call<num>('counter.reset');
    final incremented = await NativeRPC.call<num>('counter.increment');
    expect(incremented.toInt(), 1);
  });
}
