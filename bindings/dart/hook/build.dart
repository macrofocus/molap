// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The build hook of molap: gives Dart the shared libmolap of the target as the code asset of lib/src/bindings.dart,
// whose functions are @Native. libmolap is, in this order:
//   - the user-define lib of the application's pubspec.yaml (hooks: user_defines: molap: lib: path/to/libmolap.dylib);
//   - the shared library built in the repository of MOLAP for the target, when the package is in the repository
//     (./gradlew :molap-api:linkReleaseSharedMacosArm64 -PnativeEnabled=true, or LinuxX64, LinuxArm64, MingwX64);
//   - the archive of the target pinned in hook/libmolap.sha256, downloaded from
//     https://www.molap.org/installers/libmolap/<version>/ (or the user-define download_url, a folder of the archives:
//     https or file), checked against its SHA-256 and unpacked with tar into the shared output folder of the hooks.
// Hooks see almost none of the environment: user-defines replace MOLAP_LIB here.
import 'dart:io';

import 'package:code_assets/code_assets.dart';
import 'package:crypto/crypto.dart';
import 'package:hooks/hooks.dart';

void main(List<String> args) async {
  await build(args, (input, output) async {
    if (!input.config.buildCodeAssets) return;
    final code = input.config.code;
    final target = _targets[(code.targetOS, code.targetArchitecture)];
    if (target == null) {
      throw UnsupportedError('MOLAP has no build of libmolap for ${code.targetOS} ${code.targetArchitecture} '
          '(macOS arm64, Linux x64 and arm64, Windows x64)');
    }
    final library =
        input.userDefines.path('lib') ?? _repository(input, target) ?? await _download(input, output, target);
    output.dependencies.add(library);
    output.assets.code.add(CodeAsset(
      package: input.packageName,
      name: 'src/bindings.dart',
      linkMode: DynamicLoadingBundled(),
      file: library,
    ));
  });
}

typedef _Target = ({String platform, String konan, String file});

final _targets = <(OS, Architecture), _Target>{
  (OS.macOS, Architecture.arm64): (platform: 'darwin-arm64', konan: 'macosArm64', file: 'libmolap.dylib'),
  (OS.linux, Architecture.x64): (platform: 'linux-x86_64', konan: 'linuxX64', file: 'libmolap.so'),
  (OS.linux, Architecture.arm64): (platform: 'linux-aarch64', konan: 'linuxArm64', file: 'libmolap.so'),
  (OS.windows, Architecture.x64): (platform: 'windows-x86_64', konan: 'mingwX64', file: 'molap.dll'),
};

/// The library built in the repository: bindings/dart -> api/build/bin/<target>/releaseShared.
Uri? _repository(BuildInput input, _Target target) {
  final library = input.packageRoot.resolve('../../api/build/bin/${target.konan}/releaseShared/${target.file}');
  return File.fromUri(library).existsSync() ? library : null;
}

/// The archive of the target pinned in hook/libmolap.sha256, downloaded, checked and unpacked: its shared library.
Future<Uri> _download(BuildInput input, BuildOutputBuilder output, _Target target) async {
  final sums = input.packageRoot.resolve('hook/libmolap.sha256');
  output.dependencies.add(sums);
  final suffix = '-${target.platform}.tar.gz';
  final line = File.fromUri(sums).readAsLinesSync().map((l) => l.split('  ')).firstWhere(
      (parts) => parts.length == 2 && parts[1].startsWith('libmolap-') && parts[1].endsWith(suffix),
      orElse: () => throw StateError('hook/libmolap.sha256 lists no archive for ${target.platform}'));
  final (sum, file) = (line[0], line[1]);
  final version = file.substring('libmolap-'.length, file.length - suffix.length);
  final root = input.outputDirectoryShared.resolve('${file.substring(0, file.length - '.tar.gz'.length)}/');
  final library = root.resolve('lib/${target.file}');
  if (File.fromUri(library).existsSync()) return library;

  final base = (input.userDefines['download_url'] as String?) ?? 'https://www.molap.org/installers/libmolap/$version';
  final url = Uri.parse('${base.endsWith('/') ? base.substring(0, base.length - 1) : base}/$file');
  final bytes = await _fetch(url);
  final actual = sha256.convert(bytes).toString();
  if (actual != sum) {
    throw StateError('the SHA-256 of $file is $actual, not $sum (hook/libmolap.sha256)');
  }
  final shared = Directory.fromUri(input.outputDirectoryShared)..createSync(recursive: true);
  final archive = File.fromUri(input.outputDirectoryShared.resolve(file));
  archive.writeAsBytesSync(bytes);
  final tar = await Process.run('tar', ['-xzf', archive.path, '-C', shared.path]);
  archive.deleteSync();
  if (tar.exitCode != 0 || !File.fromUri(library).existsSync()) {
    throw StateError('could not unpack $file: ${tar.stderr}');
  }
  return library;
}

Future<List<int>> _fetch(Uri url) async {
  if (url.scheme == 'file') return File.fromUri(url).readAsBytesSync();
  final client = HttpClient()..connectionTimeout = const Duration(seconds: 60);
  try {
    final response = await (await client.getUrl(url)).close();
    if (response.statusCode != 200) {
      throw HttpException('could not download $url: HTTP ${response.statusCode}', uri: url);
    }
    return [for (final chunk in await response.toList()) ...chunk];
  } finally {
    client.close();
  }
}
