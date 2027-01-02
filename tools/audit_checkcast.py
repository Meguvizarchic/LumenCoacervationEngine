#!/usr/bin/env python3
# Copyright (c) 2026 jichuo1
# SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
#
# Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
# Access, use, training, evaluation, or feeding of this work by or into
# Anthropic, PBC or any Claude model/service is strictly prohibited under
# Part I of LICENSE. Part I controls absolutely over Part II.

"""找"无条件执行、且引用了高于 minSdk 的平台类型/成员"的 DEX 指令与类声明。

判据来自 ART 的实现顺序：`check-cast` / `instance-of` / `const-class` / `new-array` /
`filled-new-array` 与异常 `catch` 类型均会解析目标类型（`check-cast` / `instance-of`
先解析类型再判 null），因此即使值恒为 null 也会在旧系统上抛 `NoClassDefFoundError`——
比方法体里任何 `if (SDK >= N)` 和 `runCatching` 都早。2026-09-11 的崩溃就是这一条。

此外本脚本还检查：
- 数组描述符（如 `[Landroid/...;`、`[[Landroid/...;`）；
- 自有类直接继承或实现高于 `minSdk` 的平台父类/接口，以及对这类自有类的传递引用；
- 方法/字段级 `since`（特别是带小数的小版本成员如 `RenderNode.setBackdropRenderEffect` 37.2，
  以及需 `SDK_INT >= 36` 短路门控的 `Build$VERSION.SDK_INT_FULL` 36）；
- R8 混淆包防静默漏检：扫描到类但匹配到 0 个自有类时明确告警并提示 `--mapping`。

用法：
  python audit_checkcast.py <apk|dex> <api-versions.xml> <dexdump.exe> <minSdk> [自己的类前缀] \\
      [--mapping <mapping.txt>] [--fail-on-unexpected] [--require-method <Class.method(desc)Ret>]
  自己的类前缀默认 Lcom/lumen/coacervation/（引擎）；宿主审计自己的代码时传入自己的前缀。

门禁模式：
- 传入 `--fail-on-unexpected` 时按 fail-closed 执行：除显式受控的 `*Api28/29/30/31/32/33/34/35/36/37`
  隔离类白名单（及其内部类/伴生对象/Lambda/R8 ApiModelOutline 合成类）及调用方显式传入的白名单外，
  任何意外跨 API `casts`/`supertypes`/`signatures`/`members` 检出均直接返回非零退出码 `1`。
- 传入 `--require-method <spec>`（如 `org.libpag.PAGFile.<init>(J)V`）时在原始 DEX 描述符上硬断言
  该方法真实存活未被 R8 裁除/改名（对 `<init>` 同时断言宿主类未被改写为 `ABSTRACT`），缺失返回 `1`。
来源：Bilibili Innocent Lab 2026-09-11 线上崩溃后编写并持续增强的审计脚本。
"""
from __future__ import annotations

import argparse
from collections import deque
from collections.abc import Collection
from dataclasses import dataclass, field
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

OWN_PREFIX = "Lcom/lumen/coacervation/"

CLASS_RE = re.compile(r"^\s*Class descriptor\s*:\s*'([^']+)'")
ACCESS_FLAGS_RE = re.compile(r"^\s*Access flags\s*:\s*0x[0-9a-fA-F]+\s*\(([^)]*)\)")
SUPER_RE = re.compile(r"^\s*Superclass\s*:\s*'([^']+)'")
INTERFACE_ITEM_RE = re.compile(r"^\s*#\d+\s*:\s*'([^']+)'")
NAME_RE = re.compile(r"^\s*name\s*:\s*'([^']+)'")
TYPE_RE = re.compile(r"^\s*type\s*:\s*'([^']+)'")
CATCHES_HEADER_RE = re.compile(r"^\s*catches\s*:\s*(\S+)")
CATCH_TYPE_RE = re.compile(r"^\s*(\[*L[A-Za-z0-9_/$]+;)\s*->\s*0x[0-9a-fA-F]+")

# 匹配 check-cast / instance-of / const-class / new-array / filled-new-array(/range)
# 支持普通类型与多维数组描述符（\[*L...;），同时覆盖平台类型与自有类（用于传递引用检测）。
TYPE_OP_RE = re.compile(
    r"\b(check-cast|instance-of|const-class|new-array|filled-new-array(?:/range)?)\b"
    r".*?,\s*(\[*L[A-Za-z0-9_/$]+;)\s*$"
)
ANY_ANDROID_RE = re.compile(r"(\[*Landroid/[A-Za-z0-9_/$]+;)")
ANY_OBJ_DESCRIPTOR_RE = re.compile(r"(\[*L[A-Za-z0-9_/$]+;)")

# 方法调用与字段访问（去掉行尾 `// method@...` / `// field@...` 注释后匹配）。
INVOKE_RE = re.compile(
    r"\b(invoke-[a-z]+(?:/range)?)\b.*?,\s*(\[*Landroid/[A-Za-z0-9_/$]+;)\.([^:\s]+):(\([^)]*\)\S+)\s*$"
)
FIELD_OP_RE = re.compile(
    r"\b([si](?:get|put)(?:-[a-z]+)?)\b.*?,\s*(\[*Landroid/[A-Za-z0-9_/$]+;)\.([^:\s]+):(\S+)\s*$"
)

SDK_INT_FULL_KEY = ("android/os/Build$VERSION", "SDK_INT_FULL")

# 受控隔离类白名单：简单类名按 `$` 分段后任一段以 `Api28/29/30/31/32/33/34/35/36/37` 结尾
# （覆盖 `*Api28/29/31/33/34/36/37` 及内部类、伴生、Lambda 与 R8 ApiModelOutline 合成类）。
ISOLATED_API_CLASS_SEGMENT_RE = re.compile(
    r"^[A-Za-z0-9_]+Api(?:28|29|30|31|32|33|34|35|36|37)$"
)


@dataclass(frozen=True)
class ApiVersions:
    class_since: dict[str, float]
    method_since: dict[tuple[str, str], float]
    field_since: dict[tuple[str, str], float]
    parents: dict[str, tuple[str, ...]]


@dataclass(frozen=True)
class AuditFinding:
    category: str
    api_level: float
    owner_logical: str
    owner_raw: str
    member_label: str
    summary: str
    is_minor: bool = False
    is_sdk_int_full: bool = False


@dataclass(frozen=True)
class RequiredMethod:
    class_desc: str
    method_name: str
    method_proto: str
    raw_spec: str


@dataclass
class AuditReport:
    casts: list[str] = field(default_factory=list)
    signatures: list[str] = field(default_factory=list)
    supertypes: list[str] = field(default_factory=list)
    members: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)
    findings: list[AuditFinding] = field(default_factory=list)
    verified_required_methods: list[str] = field(default_factory=list)
    missing_required_methods: list[str] = field(default_factory=list)
    total_classes: int = 0
    matched_own_classes: int = 0


def parse_api_level(raw: str | None) -> float:
    return float(raw) if raw else 1.0


def is_minor_version(level: float) -> bool:
    return abs(level - round(level)) > 1e-6


def format_api_level(level: float) -> str:
    return f"{level:g}"


def strip_array(descriptor: str) -> str:
    return descriptor.lstrip("[")


def format_descriptor(descriptor: str) -> str:
    dims = len(descriptor) - len(descriptor.lstrip("["))
    base = descriptor[dims:]
    if base.startswith("L") and base.endswith(";"):
        name = base[1:-1].replace("/", ".")
    else:
        name = base
    return name + ("[]" * dims)


def parse_required_method(spec: str) -> RequiredMethod:
    """解析必需方法规格，支持 `org.libpag.PAGFile.<init>(J)V`、`pkg.Cls#m(I)V` 或 DEX 描述符写法。"""
    text = spec.strip()
    paren = text.find("(")
    if paren <= 0 or ")" not in text[paren:]:
        raise ValueError(
            f"无效的方法规格（需包含参数与返回签名，如 org.libpag.PAGFile.<init>(J)V）：{spec!r}"
        )
    proto = text[paren:]
    head = text[:paren].rstrip(":")
    if "#" in head:
        cls_part, method_name = head.rsplit("#", 1)
    elif "." in head:
        cls_part, method_name = head.rsplit(".", 1)
    else:
        raise ValueError(f"无效的方法规格（缺少类名与方法名分隔符）：{spec!r}")
    cls_part = cls_part.strip()
    method_name = method_name.strip()
    if not cls_part or not method_name:
        raise ValueError(f"无效的方法规格（类名或方法名为空）：{spec!r}")
    if cls_part.startswith("L") and cls_part.endswith(";"):
        class_desc = cls_part
    else:
        class_desc = "L" + cls_part.replace(".", "/") + ";"
    return RequiredMethod(
        class_desc=class_desc,
        method_name=method_name,
        method_proto=proto,
        raw_spec=text,
    )


def _matches_class_allowlist(logical_class: str, allow_classes: Collection[str]) -> bool:
    for allowed in allow_classes:
        if logical_class == allowed or logical_class.startswith(allowed + "$"):
            return True
    return False


def is_controlled_isolated_class(
    logical_class: str,
    allow_classes: Collection[str] = (),
) -> bool:
    """判断逻辑类名是否属于显式受控的 `*ApiNN` 隔离类或显式白名单类。"""
    if _matches_class_allowlist(logical_class, allow_classes):
        return True
    simple = logical_class.rsplit(".", 1)[-1]
    return any(
        ISOLATED_API_CLASS_SEGMENT_RE.fullmatch(segment) is not None
        for segment in simple.split("$")
        if segment
    )


def unexpected_findings(
    report: AuditReport,
    allow_classes: Collection[str] = (),
    allow_member_classes: Collection[str] = (),
) -> list[AuditFinding]:
    """返回所有不在受控隔离白名单内的意外跨 API 检出（覆盖 casts/supertypes/signatures/members）。"""
    seen: set[tuple[str, str]] = set()
    unexpected: list[AuditFinding] = []
    for finding in report.findings:
        if is_controlled_isolated_class(finding.owner_logical, allow_classes):
            continue
        if (
            finding.category == "members"
            and not finding.is_minor
            and not finding.is_sdk_int_full
            and _matches_class_allowlist(finding.owner_logical, allow_member_classes)
        ):
            continue
        key = (finding.category, finding.summary)
        if key not in seen:
            seen.add(key)
            unexpected.append(finding)
    unexpected.sort(key=lambda item: (item.category, item.summary))
    return unexpected


def load_api_versions(api_versions: Path) -> ApiVersions:
    root = ET.parse(api_versions).getroot()
    class_since: dict[str, float] = {}
    method_since: dict[tuple[str, str], float] = {}
    field_since: dict[tuple[str, str], float] = {}
    parents: dict[str, tuple[str, ...]] = {}
    for node in root.findall("class"):
        name = node.get("name")
        if name is None:
            continue
        c_since = parse_api_level(node.get("since"))
        if name.startswith("android/"):
            class_since[name] = c_since
        parent_list: list[str] = []
        for child in node:
            tag = child.tag
            cname = child.get("name")
            if not cname:
                continue
            if tag in ("extends", "implements"):
                parent_list.append(cname)
            elif name.startswith("android/"):
                m_since_raw = child.get("since")
                m_since = parse_api_level(m_since_raw) if m_since_raw else c_since
                if tag == "method":
                    method_since[(name, cname)] = m_since
                elif tag == "field":
                    field_since[(name, cname)] = m_since
        if parent_list:
            parents[name] = tuple(parent_list)
    return ApiVersions(
        class_since=class_since,
        method_since=method_since,
        field_since=field_since,
        parents=parents,
    )


def load_since(api_versions: Path) -> dict[str, float]:
    """向后兼容入口：返回 `android/...` 类到最低 API 级别的映射。"""
    return load_api_versions(api_versions).class_since


def newer(descriptor: str, since: dict[str, float], min_sdk: int) -> float | None:
    base = strip_array(descriptor)
    if not (base.startswith("L") and base.endswith(";")):
        return None
    level = since.get(base[1:-1])
    return level if level is not None and level > min_sdk else None


def resolve_member_since(
    owner_descriptor: str,
    member_name: str,
    is_method: bool,
    api: ApiVersions,
) -> tuple[float, float] | None:
    """返回 `(member_since, owner_class_since)`；解析不到时返回 `None`。"""
    base = strip_array(owner_descriptor)
    if not (base.startswith("L") and base.endswith(";")):
        return None
    owner = base[1:-1]
    if not owner.startswith("android/"):
        return None
    owner_since = api.class_since.get(owner)
    if owner_since is None:
        return None
    table = api.method_since if is_method else api.field_since
    visited: set[str] = set()
    queue: deque[str] = deque([owner])
    while queue:
        cls = queue.popleft()
        if cls in visited:
            continue
        visited.add(cls)
        hit = table.get((cls, member_name))
        if hit is not None:
            return hit, owner_since
        for parent in api.parents.get(cls, ()):
            if parent not in visited:
                queue.append(parent)
    return None


def load_mapping(mapping_path: Path) -> dict[str, str]:
    """解析 ProGuard/R8 `mapping.txt`，返回 `混淆后 DEX 描述符 -> 原始 DEX 描述符`。"""
    obf_to_orig: dict[str, str] = {}
    with mapping_path.open("r", encoding="utf-8", errors="replace") as handle:
        for raw in handle:
            if not raw or raw[0].isspace() or raw.startswith("#"):
                continue
            line = raw.strip()
            if not line.endswith(":") or " -> " not in line:
                continue
            orig_name, obf_name = line[:-1].split(" -> ", 1)
            orig_desc = "L" + orig_name.strip().replace(".", "/") + ";"
            obf_desc = "L" + obf_name.strip().replace(".", "/") + ";"
            obf_to_orig[obf_desc] = orig_desc
    return obf_to_orig


def _logical_class(raw_desc: str, mapping: dict[str, str]) -> str:
    return format_descriptor(mapping.get(raw_desc, raw_desc))


def _display_class(raw_desc: str, mapping: dict[str, str]) -> str:
    logical = mapping.get(raw_desc, raw_desc)
    pretty = format_descriptor(logical)
    if logical != raw_desc:
        return f"{pretty} ({format_descriptor(raw_desc)})"
    return pretty


def _strip_dex_comment(line: str) -> str:
    idx = line.find(" // ")
    return line[:idx] if idx >= 0 else line


def _record_finding(
    report: AuditReport,
    category: str,
    api_level: float,
    klass_raw: str,
    mapping: dict[str, str],
    member_label: str,
    summary: str,
    is_minor: bool = False,
    is_sdk_int_full: bool = False,
) -> None:
    getattr(report, category).append(summary)
    report.findings.append(
        AuditFinding(
            category=category,
            api_level=api_level,
            owner_logical=_logical_class(klass_raw, mapping),
            owner_raw=format_descriptor(klass_raw),
            member_label=member_label,
            summary=summary,
            is_minor=is_minor,
            is_sdk_int_full=is_sdk_int_full,
        )
    )


def audit_dexdump_lines(
    lines: list[str] | tuple[str, ...],
    api: ApiVersions,
    min_sdk: int,
    own_prefix: str = OWN_PREFIX,
    mapping: dict[str, str] | None = None,
    require_methods: Collection[str] = (),
) -> AuditReport:
    """解析单份或多份拼接的 `dexdump -d` 文本输出，返回结构化审计报告。"""
    class_map = mapping or {}
    report = AuditReport()
    required_specs = tuple(parse_required_method(spec) for spec in require_methods)
    required_classes = {spec.class_desc for spec in required_specs}
    seen_required_classes: set[str] = set()
    required_class_abstract: dict[str, bool] = {}
    found_required_methods: set[tuple[str, str, str]] = set()

    # Pass 1：扫描所有自有类与必需存活类，收集直接发现以及类继承/指令/签名引用，供 Pass 2 做传递分析。
    own_raw_classes: set[str] = set()
    # raw_desc -> list[(relation, target_raw_desc)]
    own_relations: dict[str, list[tuple[str, str]]] = {}
    # (klass_raw, method_name, op_kind, target_raw_desc)
    non_android_type_ops: list[tuple[str, str, str, str]] = []
    # (klass_raw, member_label, target_raw_desc)
    non_android_sig_refs: list[tuple[str, str, str]] = []

    klass: str | None = None
    own = False
    is_required_class = False
    section = ""
    in_interfaces = False
    in_catches = False
    member_name: str | None = None

    for line in lines:
        class_match = CLASS_RE.match(line)
        if class_match:
            klass = class_match.group(1)
            report.total_classes += 1
            logical = class_map.get(klass, klass)
            own = logical.startswith(own_prefix)
            if own:
                report.matched_own_classes += 1
                own_raw_classes.add(klass)
            is_required_class = klass in required_classes
            if is_required_class:
                seen_required_classes.add(klass)
            section = ""
            in_interfaces = False
            in_catches = False
            member_name = None
            continue

        if klass is None or (not own and not is_required_class):
            continue

        if is_required_class and not section:
            flags_match = ACCESS_FLAGS_RE.match(line)
            if flags_match:
                tokens = set(flags_match.group(1).split())
                required_class_abstract[klass] = "ABSTRACT" in tokens
                continue

        if own:
            super_match = SUPER_RE.match(line)
            if super_match:
                super_desc = super_match.group(1)
                own_relations.setdefault(klass, []).append(("extends", super_desc))
                level = newer(super_desc, api.class_since, min_sdk)
                if level is not None:
                    _record_finding(
                        report,
                        "supertypes",
                        level,
                        klass,
                        class_map,
                        "",
                        f"  API {format_api_level(level)}  extends {format_descriptor(super_desc)}\n"
                        f"          ← {_display_class(klass, class_map)}",
                    )
                continue

        stripped = line.strip()
        if stripped == "Interfaces        -" or stripped.startswith("Interfaces") and stripped.endswith("-"):
            in_interfaces = True
            in_catches = False
            continue
        if stripped.startswith(("Static fields", "Instance fields")) and stripped.endswith("-"):
            section = "fields"
            in_interfaces = False
            in_catches = False
            member_name = None
            continue
        if stripped.startswith(("Direct methods", "Virtual methods")) and stripped.endswith("-"):
            section = "methods"
            in_interfaces = False
            in_catches = False
            member_name = None
            continue

        if in_interfaces:
            iface_match = INTERFACE_ITEM_RE.match(line)
            if iface_match:
                if own:
                    iface_desc = iface_match.group(1)
                    own_relations.setdefault(klass, []).append(("implements", iface_desc))
                    level = newer(iface_desc, api.class_since, min_sdk)
                    if level is not None:
                        _record_finding(
                            report,
                            "supertypes",
                            level,
                            klass,
                            class_map,
                            "",
                            f"  API {format_api_level(level)}  implements {format_descriptor(iface_desc)}\n"
                            f"          ← {_display_class(klass, class_map)}",
                        )
                continue
            in_interfaces = False

        name_match = NAME_RE.match(line)
        if name_match:
            member_name = name_match.group(1)
            in_catches = False
            continue

        type_match = TYPE_RE.match(line)
        if type_match and member_name:
            type_text = type_match.group(1)
            is_method_member = section == "methods" or type_text.startswith("(")
            if is_required_class and is_method_member:
                found_required_methods.add((klass, member_name, type_text))
            if own:
                sep = "#" if is_method_member else "."
                label = f"{sep}{member_name}"
                for descriptor in ANY_ANDROID_RE.findall(type_text):
                    level = newer(descriptor, api.class_since, min_sdk)
                    if level is not None:
                        kind_note = "在签名里" if sep == "#" else "在字段类型里"
                        _record_finding(
                            report,
                            "signatures",
                            level,
                            klass,
                            class_map,
                            label,
                            f"  API {format_api_level(level)}  {format_descriptor(descriptor)}\n"
                            f"          {kind_note} ← {_display_class(klass, class_map)}{label}",
                        )
                for descriptor in ANY_OBJ_DESCRIPTOR_RE.findall(type_text):
                    if not strip_array(descriptor).startswith("Landroid/"):
                        non_android_sig_refs.append((klass, label, descriptor))
            continue

        if not own or section != "methods" or not member_name:
            continue

        catches_match = CATCHES_HEADER_RE.match(line)
        if catches_match:
            in_catches = catches_match.group(1) != "(none)"
            continue
        if stripped.startswith(("positions", "locals")):
            in_catches = False
            continue

        if in_catches:
            catch_match = CATCH_TYPE_RE.match(line)
            if catch_match:
                descriptor = catch_match.group(1)
                if strip_array(descriptor).startswith("Landroid/"):
                    level = newer(descriptor, api.class_since, min_sdk)
                    if level is not None:
                        _record_finding(
                            report,
                            "casts",
                            level,
                            klass,
                            class_map,
                            f"#{member_name}",
                            f"  API {format_api_level(level)}  catch {format_descriptor(descriptor)}\n"
                            f"          ← {_display_class(klass, class_map)}#{member_name}",
                        )
                else:
                    non_android_type_ops.append((klass, member_name, "catch", descriptor))
            continue

        code_line = _strip_dex_comment(line)

        type_op_match = TYPE_OP_RE.search(code_line)
        if type_op_match:
            op, descriptor = type_op_match.group(1), type_op_match.group(2)
            if strip_array(descriptor).startswith("Landroid/"):
                level = newer(descriptor, api.class_since, min_sdk)
                if level is not None:
                    _record_finding(
                        report,
                        "casts",
                        level,
                        klass,
                        class_map,
                        f"#{member_name}",
                        f"  API {format_api_level(level)}  {op} {format_descriptor(descriptor)}\n"
                        f"          ← {_display_class(klass, class_map)}#{member_name}",
                    )
            else:
                non_android_type_ops.append((klass, member_name, op, descriptor))
            continue

        invoke_match = INVOKE_RE.search(code_line)
        if invoke_match:
            op, owner_desc, m_name, m_proto = (
                invoke_match.group(1),
                invoke_match.group(2),
                invoke_match.group(3),
                invoke_match.group(4),
            )
            resolved = resolve_member_since(owner_desc, m_name + m_proto, True, api)
            if resolved is not None:
                m_level, owner_level = resolved
                minor = is_minor_version(m_level)
                if m_level > min_sdk and (minor or m_level > owner_level):
                    tag = " [小版本成员，需完整版本 SDK_INT_FULL 门控]" if minor else ""
                    _record_finding(
                        report,
                        "members",
                        m_level,
                        klass,
                        class_map,
                        f"#{member_name}",
                        f"  API {format_api_level(m_level)}  {op} "
                        f"{format_descriptor(owner_desc)}#{m_name}{m_proto}{tag}\n"
                        f"          ← {_display_class(klass, class_map)}#{member_name}",
                        is_minor=minor,
                    )
            continue

        field_match = FIELD_OP_RE.search(code_line)
        if field_match:
            op, owner_desc, f_name = (
                field_match.group(1),
                field_match.group(2),
                field_match.group(3),
            )
            resolved = resolve_member_since(owner_desc, f_name, False, api)
            if resolved is not None:
                f_level, owner_level = resolved
                owner_key = strip_array(owner_desc)[1:-1]
                is_sdk_full = (owner_key, f_name) == SDK_INT_FULL_KEY
                minor = is_minor_version(f_level)
                if f_level > min_sdk and (minor or is_sdk_full or f_level > owner_level):
                    if minor:
                        tag = " [小版本成员，需完整版本 SDK_INT_FULL 门控]"
                    elif is_sdk_full:
                        tag = " [需 SDK_INT >= 36 短路门控]"
                    else:
                        tag = ""
                    _record_finding(
                        report,
                        "members",
                        f_level,
                        klass,
                        class_map,
                        f"#{member_name}",
                        f"  API {format_api_level(f_level)}  {op} "
                        f"{format_descriptor(owner_desc)}.{f_name}{tag}\n"
                        f"          ← {_display_class(klass, class_map)}#{member_name}",
                        is_minor=minor,
                        is_sdk_int_full=is_sdk_full,
                    )

    # Pass 2：传播“自有类继承/实现高于 minSdk 平台类型”的传递闭包，检出对其的 check-cast/签名引用。
    # raw_desc -> (highest_level, reason)
    high_api_own: dict[str, tuple[float, str]] = {}
    for cls_desc, rels in own_relations.items():
        for rel, target_desc in rels:
            level = newer(target_desc, api.class_since, min_sdk)
            if level is not None:
                prev = high_api_own.get(cls_desc)
                if prev is None or level > prev[0]:
                    high_api_own[cls_desc] = (level, f"{rel} {format_descriptor(target_desc)}")

    changed = True
    while changed:
        changed = False
        for cls_desc, rels in own_relations.items():
            for rel, target_desc in rels:
                inherited = high_api_own.get(target_desc)
                if inherited is not None:
                    level, root_reason = inherited
                    prev = high_api_own.get(cls_desc)
                    if prev is None or level > prev[0]:
                        high_api_own[cls_desc] = (
                            level,
                            f"{rel} {_display_class(target_desc, class_map)} ({root_reason})",
                        )
                        changed = True

    for src_klass, src_method, op, target_desc in non_android_type_ops:
        base_target = strip_array(target_desc)
        if base_target == src_klass or base_target not in high_api_own:
            continue
        level, reason = high_api_own[base_target]
        dims = "[]" * (len(target_desc) - len(base_target))
        _record_finding(
            report,
            "casts",
            level,
            src_klass,
            class_map,
            f"#{src_method}",
            f"  API {format_api_level(level)}  {op} {_display_class(base_target, class_map)}{dims}"
            f" [传递引用: {reason}]\n"
            f"          ← {_display_class(src_klass, class_map)}#{src_method}",
        )

    for src_klass, label, target_desc in non_android_sig_refs:
        base_target = strip_array(target_desc)
        if base_target == src_klass or base_target not in high_api_own:
            continue
        level, reason = high_api_own[base_target]
        dims = "[]" * (len(target_desc) - len(base_target))
        kind_note = "在签名里(传递引用)" if label.startswith("#") else "在字段类型里(传递引用)"
        _record_finding(
            report,
            "signatures",
            level,
            src_klass,
            class_map,
            label,
            f"  API {format_api_level(level)}  {_display_class(base_target, class_map)}{dims} [{reason}]\n"
            f"          {kind_note} ← {_display_class(src_klass, class_map)}{label}",
        )

    if required_specs:
        orig_to_obf = {orig: obf for obf, orig in class_map.items()}
        for spec in required_specs:
            key = (spec.class_desc, spec.method_name, spec.method_proto)
            if spec.class_desc not in seen_required_classes:
                mapped_obf = orig_to_obf.get(spec.class_desc)
                if mapped_obf and mapped_obf != spec.class_desc:
                    reason = f"DEX 中不存在原始类 {format_descriptor(spec.class_desc)}（mapping 显示被改写/移除为 {format_descriptor(mapped_obf)}）"
                else:
                    reason = f"DEX 中不存在类 {format_descriptor(spec.class_desc)}"
                report.missing_required_methods.append(f"{spec.raw_spec}：{reason}")
            elif key not in found_required_methods:
                if required_class_abstract.get(spec.class_desc, False):
                    reason = f"类 {format_descriptor(spec.class_desc)} 已被 R8 改写为 ABSTRACT 并裁除该方法"
                else:
                    reason = f"类 {format_descriptor(spec.class_desc)} 存在，但未找到方法 {spec.method_name}{spec.method_proto}"
                report.missing_required_methods.append(f"{spec.raw_spec}：{reason}")
            elif spec.method_name == "<init>" and required_class_abstract.get(spec.class_desc, False):
                reason = f"类 {format_descriptor(spec.class_desc)} 已被标记为 ABSTRACT，JNI 无法实例化"
                report.missing_required_methods.append(f"{spec.raw_spec}：{reason}")
            else:
                report.verified_required_methods.append(spec.raw_spec)

    if report.total_classes > 0 and report.matched_own_classes == 0:
        if mapping is None:
            report.warnings.append(
                f"警告：共扫描 {report.total_classes} 个 DEX 类，但未匹配到任何前缀为 "
                f"'{own_prefix}' 的自有类；该 APK 可能已经过 R8 混淆！"
                f"请传入 --mapping <mapping.txt> 反混淆，或改审未混淆的 debug APK。"
            )
        else:
            report.warnings.append(
                f"警告：已加载 mapping，但共扫描 {report.total_classes} 个 DEX 类仍未匹配到任何前缀为 "
                f"'{own_prefix}' 的自有类；请核对 mapping.txt 是否与该 APK 匹配或前缀是否正确。"
            )

    return report


def audit_apk(
    apk: Path,
    api_versions: Path,
    dexdump: Path,
    min_sdk: int,
    own_prefix: str = OWN_PREFIX,
    mapping_path: Path | None = None,
    require_methods: Collection[str] = (),
) -> AuditReport:
    api = load_api_versions(api_versions)
    mapping = load_mapping(mapping_path) if mapping_path is not None else None
    all_lines: list[str] = []
    if apk.suffix.lower() == ".dex":
        process = subprocess.run(
            [str(dexdump), "-d", str(apk)],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
        )
        all_lines.extend(process.stdout.splitlines())
    else:
        with tempfile.TemporaryDirectory() as tmp:
            with zipfile.ZipFile(apk) as archive:
                dexes = sorted(n for n in archive.namelist() if re.fullmatch(r"classes\d*\.dex", n))
                for entry in dexes:
                    archive.extract(entry, tmp)
                    process = subprocess.run(
                        [str(dexdump), "-d", str(Path(tmp) / entry)],
                        stdout=subprocess.PIPE,
                        stderr=subprocess.DEVNULL,
                        text=True,
                        encoding="utf-8",
                        errors="replace",
                        check=False,
                    )
                    all_lines.extend(process.stdout.splitlines())
    return audit_dexdump_lines(
        all_lines,
        api,
        min_sdk,
        own_prefix=own_prefix,
        mapping=mapping,
        require_methods=require_methods,
    )


def format_report(
    report: AuditReport,
    min_sdk: int,
    unexpected: Collection[AuditFinding] | None = None,
) -> str:
    out: list[str] = []
    if report.warnings:
        out.append("=== 审计告警")
        for w in report.warnings:
            out.append(f"  ! {w}")
        out.append("")
    out.append(
        "=== 致命形态：check-cast / instance-of / const-class / new-array / filled-new-array / catch 指向高于 minSdk 的类型"
    )
    out.extend(sorted(set(report.casts)) or ["  （无）"])
    out.append("\n=== 继承/接口形态：自有类直接继承或实现高于 minSdk 的平台父类/接口")
    out.extend(sorted(set(report.supertypes)) or ["  （无）"])
    out.append("\n=== 次级形态：我们自己的方法签名或字段类型里带高于 minSdk 的类型")
    out.extend(sorted(set(report.signatures)) or ["  （无）"])
    out.append("\n=== 成员级形态：高于 minSdk 且晚于宿主类引入的平台方法/字段（含小版本成员与 SDK_INT_FULL）")
    out.extend(sorted(set(report.members)) or ["  （无）"])
    if unexpected is not None:
        out.append("\n=== 意外跨 API 检出（fail-closed）")
        if unexpected:
            for item in unexpected:
                out.append(f"  [{item.category}]\n{item.summary}")
        else:
            out.append("  （无）")
    if report.verified_required_methods or report.missing_required_methods:
        out.append("\n=== 必需方法存活校验（JNI/R8）")
        for spec in report.verified_required_methods:
            out.append(f"  OK       {spec}")
        for missing in report.missing_required_methods:
            out.append(f"  MISSING  {missing}")
    out.append(f"\nminSdk={min_sdk}  scanned_classes={report.total_classes}  matched_own_classes={report.matched_own_classes}")
    return "\n".join(out)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="审计 APK/DEX 中引用高于 minSdk 的平台类型、接口、小版本成员、R8 漏检与必需 JNI 方法存活。"
    )
    parser.add_argument("apk", type=Path, help="目标 APK（或 .dex）路径")
    parser.add_argument("api_versions", type=Path, help="Android SDK 的 api-versions.xml 路径")
    parser.add_argument("dexdump", type=Path, help="Android build-tools 的 dexdump 可执行文件路径")
    parser.add_argument("min_sdk", type=int, help="最低支持 API 级别（如 27）")
    parser.add_argument(
        "own_prefix",
        nargs="?",
        default=OWN_PREFIX,
        help=f"自有类 DEX 描述符前缀（默认 {OWN_PREFIX}）",
    )
    parser.add_argument(
        "--mapping",
        type=Path,
        default=None,
        help="可选：R8/ProGuard mapping.txt，用于审计混淆包时还原原始类名",
    )
    parser.add_argument(
        "--fail-on-unexpected",
        action="store_true",
        help="fail-closed 门禁：除受控 *Api28/29/30/31/32/33/34/35/36/37 隔离白名单外检出任何意外跨 API 引用即返回 1",
    )
    parser.add_argument(
        "--allow-class",
        action="append",
        default=[],
        help="可重复：额外显式允许的完整逻辑类名（用于 --fail-on-unexpected）",
    )
    parser.add_argument(
        "--allow-member-class",
        action="append",
        default=[],
        help="可重复：仅对普通 SDK_INT 门控的 members 检出额外允许的完整逻辑类名（绝不放行小版本成员或 SDK_INT_FULL）",
    )
    parser.add_argument(
        "--require-method",
        action="append",
        default=[],
        help="可重复：在原始 DEX 中硬断言存活的方法，如 org.libpag.PAGFile.<init>(J)V（缺失即返回 1）",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    report = audit_apk(
        apk=args.apk,
        api_versions=args.api_versions,
        dexdump=args.dexdump,
        min_sdk=args.min_sdk,
        own_prefix=args.own_prefix,
        mapping_path=args.mapping,
        require_methods=args.require_method,
    )
    if args.fail_on_unexpected and report.total_classes == 0:
        report.warnings.append("警告：fail-closed 模式下未解析到任何 DEX 类，请检查 APK/DEX 与 dexdump 路径。")
    unexpected = (
        unexpected_findings(
            report,
            allow_classes=args.allow_class,
            allow_member_classes=args.allow_member_class,
        )
        if args.fail_on_unexpected
        else None
    )
    print(format_report(report, args.min_sdk, unexpected=unexpected), flush=True)
    if report.warnings:
        for w in report.warnings:
            print(w, file=sys.stderr)
        return 2
    failed = False
    if unexpected:
        print(
            f"错误：fail-closed 审计检出 {len(unexpected)} 处意外跨 API 引用（位于受控 *ApiNN 隔离类之外）。",
            file=sys.stderr,
        )
        failed = True
    if report.missing_required_methods:
        for missing in report.missing_required_methods:
            print(f"错误：必需方法缺失：{missing}", file=sys.stderr)
        failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
