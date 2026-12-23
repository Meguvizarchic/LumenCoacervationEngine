# Copyright (c) 2026 jichuo1
# SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
#
# Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
# Access, use, training, evaluation, or feeding of this work by or into
# Anthropic, PBC or any Claude model/service is strictly prohibited under
# Part I of LICENSE. Part I controls absolutely over Part II.

import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parent / "audit_checkcast.py"
SPEC = importlib.util.spec_from_file_location("audit_checkcast", SCRIPT)
AUDIT = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = AUDIT
SPEC.loader.exec_module(AUDIT)


SAMPLE_API_XML = """<?xml version="1.0" encoding="utf-8"?>
<api version="3">
  <class name="android/os/Build$VERSION" since="1">
    <extends name="java/lang/Object"/>
    <field name="SDK_INT" since="4"/>
    <field name="SDK_INT_FULL" since="36"/>
  </class>
  <class name="android/content/Context" since="1">
    <extends name="java/lang/Object"/>
    <method name="getMainExecutor()Ljava/util/concurrent/Executor;" since="28"/>
  </class>
  <class name="android/app/Activity" since="1">
    <extends name="android/content/Context"/>
  </class>
  <class name="android/graphics/RenderNode" since="29">
    <extends name="java/lang/Object"/>
    <method name="beginRecording()Landroid/graphics/RecordingCanvas;"/>
    <method name="setBackdropRenderEffect(Landroid/graphics/RenderEffect;)Z" since="37.2"/>
  </class>
  <class name="android/graphics/RenderEffect" since="31">
    <extends name="java/lang/Object"/>
  </class>
  <class name="android/graphics/RuntimeShader" since="33">
    <extends name="android/graphics/Shader"/>
    <method name="setFloatUniform(Ljava/lang/String;F)V"/>
  </class>
  <class name="android/graphics/ImageDecoder$DecodeException" since="28">
    <extends name="java/io/IOException"/>
  </class>
  <class name="android/window/OnBackAnimationCallback" since="34">
    <extends name="java/lang/Object"/>
  </class>
</api>
"""


class AuditCheckcastTest(unittest.TestCase):
    def _load_api(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "api-versions.xml"
            path.write_text(SAMPLE_API_XML, encoding="utf-8")
            return AUDIT.load_api_versions(path)

    def test_array_descriptors_and_extra_type_opcodes_and_catches(self):
        api = self._load_api()
        dexdump = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Leaky;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Interfaces        -",
            "  Instance fields   -",
            "    #0              : (in Lcom/lumen/coacervation/engine/Leaky;)",
            "      name          : 'effects'",
            "      type          : '[Landroid/graphics/RenderEffect;'",
            "  Direct methods    -",
            "    #0              : (in Lcom/lumen/coacervation/engine/Leaky;)",
            "      name          : 'run'",
            "      type          : '([[Landroid/graphics/RenderNode;)V'",
            "      0000: check-cast v0, [Landroid/graphics/RenderEffect; // type@0001",
            "      0002: instance-of v1, v0, [[Landroid/graphics/RenderNode; // type@0002",
            "      0004: const-class v2, Landroid/graphics/RuntimeShader; // type@0003",
            "      0006: new-array v3, v1, [Landroid/graphics/RenderEffect; // type@0004",
            "      0008: filled-new-array {v0, v1}, [Landroid/graphics/RuntimeShader; // type@0005",
            "      000a: filled-new-array/range {v0, v1, v2}, [Landroid/graphics/RenderNode; // type@0006",
            "      000c: new-array v4, v1, [I // type@0007",
            "      catches       : 1",
            "        0x0000 - 0x000c",
            "          Landroid/graphics/ImageDecoder$DecodeException; -> 0x0010",
            "          <any> -> 0x0014",
            "      positions     :",
        ]
        report = AUDIT.audit_dexdump_lines(dexdump, api, min_sdk=27)
        casts_text = "\n".join(report.casts)
        sigs_text = "\n".join(report.signatures)

        self.assertIn("check-cast android.graphics.RenderEffect[]", casts_text)
        self.assertIn("instance-of android.graphics.RenderNode[][]", casts_text)
        self.assertIn("const-class android.graphics.RuntimeShader", casts_text)
        self.assertIn("new-array android.graphics.RenderEffect[]", casts_text)
        self.assertIn("filled-new-array android.graphics.RuntimeShader[]", casts_text)
        self.assertIn("filled-new-array/range android.graphics.RenderNode[]", casts_text)
        self.assertIn("catch android.graphics.ImageDecoder$DecodeException", casts_text)
        self.assertIn("android.graphics.RenderEffect[]", sigs_text)
        self.assertIn("在字段类型里 ← com.lumen.coacervation.engine.Leaky.effects", sigs_text)
        self.assertIn("android.graphics.RenderNode[][]", sigs_text)
        self.assertIn("在签名里 ← com.lumen.coacervation.engine.Leaky#run", sigs_text)
        self.assertEqual([], report.warnings)

    def test_minor_version_and_sdk_int_full_and_inherited_member_since(self):
        api = self._load_api()
        dexdump = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Versioned;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
            "    #0              : (in Lcom/lumen/coacervation/engine/Versioned;)",
            "      name          : 'check'",
            "      type          : '(Landroid/app/Activity;Landroid/graphics/RenderNode;Landroid/graphics/RuntimeShader;)V'",
            "      0000: sget v0, Landroid/os/Build$VERSION;.SDK_INT:I // field@0001",
            "      0002: sget v1, Landroid/os/Build$VERSION;.SDK_INT_FULL:I // field@0002",
            "      0004: invoke-virtual {v2, v3}, Landroid/graphics/RenderNode;.setBackdropRenderEffect:(Landroid/graphics/RenderEffect;)Z // method@0003",
            "      0006: invoke-virtual {v4, v5, v6}, Landroid/graphics/RuntimeShader;.setFloatUniform:(Ljava/lang/String;F)V // method@0004",
            "      0008: invoke-virtual {v7}, Landroid/app/Activity;.getMainExecutor:()Ljava/util/concurrent/Executor; // method@0005",
            "      catches       : (none)",
        ]
        report = AUDIT.audit_dexdump_lines(dexdump, api, min_sdk=27)
        members_text = "\n".join(report.members)

        self.assertIn("API 36  sget android.os.Build$VERSION.SDK_INT_FULL [需 SDK_INT >= 36 短路门控]", members_text)
        self.assertIn(
            "API 37.2  invoke-virtual android.graphics.RenderNode#setBackdropRenderEffect(Landroid/graphics/RenderEffect;)Z [小版本成员，需完整版本 SDK_INT_FULL 门控]",
            members_text,
        )
        self.assertIn("API 28  invoke-virtual android.app.Activity#getMainExecutor()Ljava/util/concurrent/Executor;", members_text)
        # SDK_INT (API 4) is <= minSdk 27 and must not appear as a reported field access.
        self.assertEqual(3, len(report.members))
        self.assertNotIn("Build$VERSION.SDK_INT\n", members_text)
        self.assertNotIn("Build$VERSION.SDK_INT ", members_text)
        # RuntimeShader.setFloatUniform has member_since == owner_class_since (33) and is not a minor version.
        self.assertNotIn("setFloatUniform", members_text)

    def test_own_class_implementing_high_api_interface_and_transitive_cast(self):
        api = self._load_api()
        dexdump = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/BackRelay;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Interfaces        -",
            "    #0              : 'Landroid/window/OnBackAnimationCallback;'",
            "  Direct methods    -",
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/BackChild;'",
            "  Superclass        : 'Lcom/lumen/coacervation/engine/BackRelay;'",
            "  Interfaces        -",
            "  Direct methods    -",
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Caller;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Instance fields   -",
            "    #0              : (in Lcom/lumen/coacervation/engine/Caller;)",
            "      name          : 'cb'",
            "      type          : 'Lcom/lumen/coacervation/engine/BackRelay;'",
            "  Direct methods    -",
            "    #0              : (in Lcom/lumen/coacervation/engine/Caller;)",
            "      name          : 'wire'",
            "      type          : '(Ljava/lang/Object;)V'",
            "      0000: check-cast v0, Lcom/lumen/coacervation/engine/BackChild; // type@0010",
            "      catches       : (none)",
        ]
        report = AUDIT.audit_dexdump_lines(dexdump, api, min_sdk=27)
        supertypes_text = "\n".join(report.supertypes)
        casts_text = "\n".join(report.casts)
        sigs_text = "\n".join(report.signatures)

        self.assertIn("API 34  implements android.window.OnBackAnimationCallback", supertypes_text)
        self.assertIn("← com.lumen.coacervation.engine.BackRelay", supertypes_text)
        self.assertIn("check-cast com.lumen.coacervation.engine.BackChild [传递引用:", casts_text)
        self.assertIn("← com.lumen.coacervation.engine.Caller#wire", casts_text)
        self.assertIn("com.lumen.coacervation.engine.BackRelay [implements android.window.OnBackAnimationCallback]", sigs_text)
        self.assertIn("在字段类型里(传递引用) ← com.lumen.coacervation.engine.Caller.cb", sigs_text)

    def test_r8_obfuscated_apk_warns_without_mapping_and_resolves_with_mapping(self):
        api = self._load_api()
        dexdump = [
            "  Class descriptor  : 'La/b/c;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
            "    #0              : (in La/b/c;)",
            "      name          : 'a'",
            "      type          : '(Ljava/lang/Object;)V'",
            "      0000: check-cast v0, Landroid/graphics/RenderEffect; // type@0001",
            "      catches       : (none)",
        ]
        # Without mapping: must emit R8 warning instead of silently reporting clean.
        without_map = AUDIT.audit_dexdump_lines(dexdump, api, min_sdk=27)
        self.assertEqual(1, without_map.total_classes)
        self.assertEqual(0, without_map.matched_own_classes)
        self.assertEqual(1, len(without_map.warnings))
        self.assertIn("R8", without_map.warnings[0])
        self.assertIn("--mapping", without_map.warnings[0])

        # With mapping: restores logical name and catches the check-cast.
        with tempfile.TemporaryDirectory() as tmp:
            mapping_file = Path(tmp) / "mapping.txt"
            mapping_file.write_text(
                "# compiler: R8\n"
                "com.lumen.coacervation.engine.ObfuscatedHost -> a.b.c:\n"
                "    1:2:void run(java.lang.Object):10:11 -> a\n",
                encoding="utf-8",
            )
            mapping = AUDIT.load_mapping(mapping_file)
        with_map = AUDIT.audit_dexdump_lines(dexdump, api, min_sdk=27, mapping=mapping)
        self.assertEqual(1, with_map.matched_own_classes)
        self.assertEqual([], with_map.warnings)
        self.assertIn("check-cast android.graphics.RenderEffect", "\n".join(with_map.casts))
        self.assertIn("com.lumen.coacervation.engine.ObfuscatedHost (a.b.c)#a", "\n".join(with_map.casts))

    def test_cli_parser_preserves_legacy_positional_args_and_supports_mapping(self):
        parser = AUDIT.build_parser()
        legacy = parser.parse_args(["app.apk", "api.xml", "dexdump", "27", "Lcom/host/"])
        self.assertEqual(27, legacy.min_sdk)
        self.assertEqual("Lcom/host/", legacy.own_prefix)
        self.assertIsNone(legacy.mapping)

        with_flag = parser.parse_args(["app.apk", "api.xml", "dexdump", "27", "--mapping", "m.txt"])
        self.assertEqual(AUDIT.OWN_PREFIX, with_flag.own_prefix)
        self.assertEqual(Path("m.txt"), with_flag.mapping)


if __name__ == "__main__":
    unittest.main()
