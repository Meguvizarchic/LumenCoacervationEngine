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

        with_flag = parser.parse_args([
            "app.apk",
            "api.xml",
            "dexdump",
            "27",
            "--mapping",
            "m.txt",
            "--fail-on-unexpected",
            "--allow-class",
            "com.lumen.coacervation.engine.ExplicitAllowed",
            "--allow-member-class",
            "com.lumen.coacervation.engine.MemberAllowed",
            "--require-method",
            "org.libpag.PAGFile.<init>(J)V",
        ])
        self.assertEqual(AUDIT.OWN_PREFIX, with_flag.own_prefix)
        self.assertEqual(Path("m.txt"), with_flag.mapping)
        self.assertTrue(with_flag.fail_on_unexpected)
        self.assertEqual(["com.lumen.coacervation.engine.ExplicitAllowed"], with_flag.allow_class)
        self.assertEqual(["com.lumen.coacervation.engine.MemberAllowed"], with_flag.allow_member_class)
        self.assertEqual(["org.libpag.PAGFile.<init>(J)V"], with_flag.require_method)

    def test_controlled_isolated_class_and_fail_closed_allowlists(self):
        self.assertTrue(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.host.RenderTargetBackdropApi37"))
        self.assertTrue(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.runtime.ThermalHeadroomBackendApi36$Relay"))
        self.assertTrue(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.glow.GlowChromeBlurApi31$$ExternalSyntheticLambda0"))
        self.assertTrue(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.motion.pager.PageTextChain$AnimationMatrixApi29"))
        self.assertFalse(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.host.LumenSurfaceSession$Entry"))
        self.assertFalse(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.host.ApiHelper"))
        self.assertFalse(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.host.LegacyApi27"))
        self.assertFalse(AUDIT.is_controlled_isolated_class("com.lumen.coacervation.engine.host.FutureApi38"))
        self.assertTrue(
            AUDIT.is_controlled_isolated_class(
                "com.lumen.coacervation.engine.host.CustomHost$Inner",
                allow_classes=("com.lumen.coacervation.engine.host.CustomHost",),
            )
        )

        api = self._load_api()
        dexdump = [
            # Controlled *Api37 isolated class: allowed under fail-closed.
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/host/RenderTargetBackdropApi37;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
            "    #0              : (in Lcom/lumen/coacervation/engine/host/RenderTargetBackdropApi37;)",
            "      name          : 'draw'",
            "      type          : '(Landroid/graphics/RenderNode;Landroid/graphics/RenderEffect;)V'",
            "      0000: sget v0, Landroid/os/Build$VERSION;.SDK_INT_FULL:I // field@0001",
            "      0002: invoke-virtual {v1, v2}, Landroid/graphics/RenderNode;.setBackdropRenderEffect:(Landroid/graphics/RenderEffect;)Z // method@0002",
            "      catches       : (none)",
            # Ordinary API 27 class using API 28 member (guarded by SDK_INT) -> allowed ONLY via --allow-member-class.
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/host/GuardedHost;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
            "    #0              : (in Lcom/lumen/coacervation/engine/host/GuardedHost;)",
            "      name          : 'exec'",
            "      type          : '(Landroid/app/Activity;)V'",
            "      0000: invoke-virtual {v1}, Landroid/app/Activity;.getMainExecutor:()Ljava/util/concurrent/Executor; // method@0003",
            "      catches       : (none)",
            # Ordinary API 27 class leaking minor-version 37.2 + SDK_INT_FULL -> NEVER allowed via --allow-member-class!
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/host/MinorLeakHost;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
            "    #0              : (in Lcom/lumen/coacervation/engine/host/MinorLeakHost;)",
            "      name          : 'bad'",
            "      type          : '(Ljava/lang/Object;)V'",
            "      0000: sget v0, Landroid/os/Build$VERSION;.SDK_INT_FULL:I // field@0001",
            "      0002: invoke-virtual {v1, v2}, Landroid/graphics/RenderNode;.setBackdropRenderEffect:(Landroid/graphics/RenderEffect;)Z // method@0002",
            "      catches       : (none)",
        ]
        report = AUDIT.audit_dexdump_lines(dexdump, api, min_sdk=27)

        # Without member allowlist: GuardedHost (1) + MinorLeakHost (2) = 3 unexpected; RenderTargetBackdropApi37 = 0.
        unexpected_default = AUDIT.unexpected_findings(report)
        self.assertEqual(3, len(unexpected_default))
        self.assertTrue(all("RenderTargetBackdropApi37" not in f.owner_logical for f in unexpected_default))

        # With --allow-member-class on BOTH hosts: GuardedHost passes, MinorLeakHost STILL fails (2 findings)!
        unexpected_with_member_allow = AUDIT.unexpected_findings(
            report,
            allow_member_classes=(
                "com.lumen.coacervation.engine.host.GuardedHost",
                "com.lumen.coacervation.engine.host.MinorLeakHost",
            ),
        )
        self.assertEqual(2, len(unexpected_with_member_allow))
        self.assertTrue(all(f.owner_logical == "com.lumen.coacervation.engine.host.MinorLeakHost" for f in unexpected_with_member_allow))
        self.assertTrue(any(f.is_minor for f in unexpected_with_member_allow))
        self.assertTrue(any(f.is_sdk_int_full for f in unexpected_with_member_allow))

    def test_require_method_pag_file_init_survival_positive_and_negative_cases(self):
        api = self._load_api()
        spec = "org.libpag.PAGFile.<init>(J)V"
        parsed = AUDIT.parse_required_method(spec)
        self.assertEqual("Lorg/libpag/PAGFile;", parsed.class_desc)
        self.assertEqual("<init>", parsed.method_name)
        self.assertEqual("(J)V", parsed.method_proto)
        self.assertEqual(parsed.class_desc, AUDIT.parse_required_method("Lorg/libpag/PAGFile;#<init>(J)V").class_desc)
        with self.assertRaises(ValueError):
            AUDIT.parse_required_method("org.libpag.PAGFile.noProto")
        with self.assertRaises(ValueError):
            AUDIT.parse_required_method("NoDot(J)V")

        # 1. Positive: concrete PAGFile with <init>(J)V survives.
        dexdump_ok = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Clean;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Class descriptor  : 'Lorg/libpag/PAGFile;'",
            "  Access flags      : 0x0001 (PUBLIC)",
            "  Superclass        : 'Lorg/libpag/PAGComposition;'",
            "  Direct methods    -",
            "    #0              : (in Lorg/libpag/PAGFile;)",
            "      name          : '<init>'",
            "      type          : '(J)V'",
        ]
        ok_report = AUDIT.audit_dexdump_lines(dexdump_ok, api, min_sdk=27, require_methods=(spec,))
        self.assertEqual([spec], ok_report.verified_required_methods)
        self.assertEqual([], ok_report.missing_required_methods)

        # 2. Negative: R8 turned PAGFile ABSTRACT and stripped <init>(J)V.
        dexdump_abstract_stripped = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Clean;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Class descriptor  : 'Lorg/libpag/PAGFile;'",
            "  Access flags      : 0x0401 (PUBLIC ABSTRACT)",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
        ]
        bad_abstract = AUDIT.audit_dexdump_lines(dexdump_abstract_stripped, api, min_sdk=27, require_methods=(spec,))
        self.assertEqual([], bad_abstract.verified_required_methods)
        self.assertEqual(1, len(bad_abstract.missing_required_methods))
        self.assertIn("ABSTRACT", bad_abstract.missing_required_methods[0])

        # 3. Negative: Class exists and is concrete, but <init>(J)V was stripped.
        dexdump_missing_ctor = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Clean;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Class descriptor  : 'Lorg/libpag/PAGFile;'",
            "  Access flags      : 0x0001 (PUBLIC)",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
            "    #0              : (in Lorg/libpag/PAGFile;)",
            "      name          : '<init>'",
            "      type          : '()V'",
        ]
        bad_ctor = AUDIT.audit_dexdump_lines(dexdump_missing_ctor, api, min_sdk=27, require_methods=(spec,))
        self.assertEqual(1, len(bad_ctor.missing_required_methods))
        self.assertIn("<init>(J)V", bad_ctor.missing_required_methods[0])

        # 4. Negative: Class is ABSTRACT even if <init>(J)V still exists -> JNI cannot instantiate.
        dexdump_abstract_with_ctor = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Clean;'",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Class descriptor  : 'Lorg/libpag/PAGFile;'",
            "  Access flags      : 0x0401 (PUBLIC ABSTRACT)",
            "  Superclass        : 'Ljava/lang/Object;'",
            "  Direct methods    -",
            "    #0              : (in Lorg/libpag/PAGFile;)",
            "      name          : '<init>'",
            "      type          : '(J)V'",
        ]
        bad_abstract_ctor = AUDIT.audit_dexdump_lines(dexdump_abstract_with_ctor, api, min_sdk=27, require_methods=(spec,))
        self.assertEqual(1, len(bad_abstract_ctor.missing_required_methods))
        self.assertIn("ABSTRACT", bad_abstract_ctor.missing_required_methods[0])

        # 5. Negative: Class completely removed/renamed in mapping.
        dexdump_missing_class = [
            "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Clean;'",
            "  Superclass        : 'Ljava/lang/Object;'",
        ]
        bad_missing = AUDIT.audit_dexdump_lines(
            dexdump_missing_class,
            api,
            min_sdk=27,
            mapping={"La/b/p;": "Lorg/libpag/PAGFile;"},
            require_methods=(spec,),
        )
        self.assertEqual(1, len(bad_missing.missing_required_methods))
        self.assertIn("a.b.p", bad_missing.missing_required_methods[0])

    def test_cli_main_fail_closed_and_require_method_exit_codes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            api_xml = root / "api-versions.xml"
            api_xml.write_text(SAMPLE_API_XML, encoding="utf-8")
            fake_dex = root / "classes.dex"
            fake_dex.write_bytes(b"dex")
            dump_txt = root / "dump.txt"
            fake_dexdump = root / "dexdump"
            fake_dexdump.write_text(
                f"#!/bin/sh\ncat '{dump_txt}'\n",
                encoding="utf-8",
            )
            fake_dexdump.chmod(0o755)

            # Case A: Clean controlled Api31 class + surviving PAGFile.<init>(J)V -> exit 0.
            dump_txt.write_text(
                "\n".join([
                    "  Class descriptor  : 'Lcom/lumen/coacervation/engine/SafeApi31;'",
                    "  Superclass        : 'Ljava/lang/Object;'",
                    "  Direct methods    -",
                    "    #0              : (in Lcom/lumen/coacervation/engine/SafeApi31;)",
                    "      name          : 'blur'",
                    "      type          : '(Ljava/lang/Object;)V'",
                    "      0000: check-cast v0, Landroid/graphics/RenderEffect; // type@0001",
                    "      catches       : (none)",
                    "  Class descriptor  : 'Lorg/libpag/PAGFile;'",
                    "  Access flags      : 0x0001 (PUBLIC)",
                    "  Superclass        : 'Ljava/lang/Object;'",
                    "  Direct methods    -",
                    "    #0              : (in Lorg/libpag/PAGFile;)",
                    "      name          : '<init>'",
                    "      type          : '(J)V'",
                ]),
                encoding="utf-8",
            )
            rc_clean = AUDIT.main([
                str(fake_dex),
                str(api_xml),
                str(fake_dexdump),
                "27",
                "--fail-on-unexpected",
                "--require-method",
                "org.libpag.PAGFile.<init>(J)V",
            ])
            self.assertEqual(0, rc_clean)

            # Case B: Unexpected check-cast in non-isolated API 27 class -> exit 1 under --fail-on-unexpected.
            dump_txt.write_text(
                "\n".join([
                    "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Leaky;'",
                    "  Superclass        : 'Ljava/lang/Object;'",
                    "  Direct methods    -",
                    "    #0              : (in Lcom/lumen/coacervation/engine/Leaky;)",
                    "      name          : 'boom'",
                    "      type          : '(Ljava/lang/Object;)V'",
                    "      0000: check-cast v0, Landroid/graphics/RenderEffect; // type@0001",
                    "      catches       : (none)",
                    "  Class descriptor  : 'Lorg/libpag/PAGFile;'",
                    "  Access flags      : 0x0001 (PUBLIC)",
                    "  Superclass        : 'Ljava/lang/Object;'",
                    "  Direct methods    -",
                    "    #0              : (in Lorg/libpag/PAGFile;)",
                    "      name          : '<init>'",
                    "      type          : '(J)V'",
                ]),
                encoding="utf-8",
            )
            rc_leak = AUDIT.main([
                str(fake_dex),
                str(api_xml),
                str(fake_dexdump),
                "27",
                "--fail-on-unexpected",
                "--require-method",
                "org.libpag.PAGFile.<init>(J)V",
            ])
            self.assertEqual(1, rc_leak)

            # Case C: Missing PAGFile.<init>(J)V -> exit 1 even when API checks pass.
            dump_txt.write_text(
                "\n".join([
                    "  Class descriptor  : 'Lcom/lumen/coacervation/engine/Clean;'",
                    "  Superclass        : 'Ljava/lang/Object;'",
                ]),
                encoding="utf-8",
            )
            rc_missing_pag = AUDIT.main([
                str(fake_dex),
                str(api_xml),
                str(fake_dexdump),
                "27",
                "--fail-on-unexpected",
                "--require-method",
                "org.libpag.PAGFile.<init>(J)V",
            ])
            self.assertEqual(1, rc_missing_pag)

            # Case D: Empty DEX under --fail-on-unexpected -> warning exit 2.
            dump_txt.write_text("", encoding="utf-8")
            rc_empty = AUDIT.main([
                str(fake_dex),
                str(api_xml),
                str(fake_dexdump),
                "27",
                "--fail-on-unexpected",
            ])
            self.assertEqual(2, rc_empty)


if __name__ == "__main__":
    unittest.main()
