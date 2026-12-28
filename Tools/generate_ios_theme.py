#!/usr/bin/env python3
"""Derive the four Telegram theme palettes and their wire paths from pinned Swift.

Only the generated data is shipped. No repository clone, Swift compiler or UIKit
is needed. This reads the constructor expressions in makeDefault*PresentationTheme
and the *encoder* in PresentationThemeCodable, including CodingKeys.rawValue.
The expression reader only accepts the pinned subset of Swift. It never executes
source text. Review new constructors / UIColor arithmetic when updating the pin.
"""
from __future__ import annotations

import argparse
import ast
import colorsys
from dataclasses import dataclass
import hashlib
from pathlib import Path
import re
import tempfile
import time
import urllib.request

REVISION = "4334a025cfdfcbf10ed5d98d5f07914797e7c19f"
DIGESTS = {
    "DefaultDayPresentationTheme": "7bf8e82dc967216b70654f04e5a9bf54866af7ce9c2dd4711770dc06c0533a00",
    "DefaultDarkPresentationTheme": "30d5c2f732a82bfd83d91e10be0e444ff95993c3ed32b5bf06358428ca157506",
    "DefaultDarkTintedPresentationTheme": "045c71887bd5eddac142effeceb5152902ae765f45fc23b715fe2581ae11aeb9",
    "PresentationThemeCodable": "ca445f84fc0b314f10ebc580de9e78ddcce7d8ec476020486977a09de9608f4d",
    "UIKitUtils": "e4bad639084dc2173862d0f48bee6973c54262136d4dca3a1245279e2ed26963",
    "MakePresentationTheme": "d05cff84f85d4796b74f3cebe4ef8c32b961230b2b6761f019833189f33e0bd4",
    "PresentationThemeCoder": "38b22b55c560bfe0221842cc6152c1067945398aeb31c9de39574208b0901101",
}
OUTPUT = Path(__file__).resolve().parents[1] / "rustgram-core/src/ios_theme_palette.rs"


def sources(directory: Path, download: bool) -> dict[str, str]:
    result = {}
    for name, digest in DIGESTS.items():
        path = directory / f"{name}.swift"
        if download:
            folder = "Display/Source" if name == "UIKitUtils" else "TelegramPresentationData/Sources"
            url = f"https://raw.githubusercontent.com/TelegramMessenger/Telegram-iOS/{REVISION}/submodules/{folder}/{path.name}"
            for attempt in range(5):
                try:
                    with urllib.request.urlopen(url, timeout=40) as response:
                        path.write_bytes(response.read(1_048_576))
                    break
                except OSError:
                    if attempt == 4:
                        raise
                    time.sleep(min(10, 2 ** attempt))
        data = path.read_bytes()
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError(f"Unexpected Swift source: {path}")
        result[name] = data.decode("utf-8")
    return result


def clamp(value):
    return max(0.0, min(1.0, value))


@dataclass(frozen=True)
class Color:
    rgb: tuple[float, float, float]
    alpha: float = 1.0

    @classmethod
    def ui(cls, *, rgb=None, white=None, alpha=1.0):
        channels = (white,) * 3 if rgb is None else tuple(((rgb >> i) & 255) / 255 for i in (16, 8, 0))
        return cls(channels, alpha)

    @property
    def argb(self):
        # Display/Source/UIKitUtils.swift truncates, including the alpha byte.
        return sum(int(clamp(c) * 255) << shift for c, shift in zip((self.alpha, *self.rgb), (24, 16, 8, 0)))

    @property
    def lightness(self):
        return sum(c * weight for c, weight in zip(self.rgb, (0.2126, 0.7152, 0.0722)))

    def multiply(self, hue=1, saturation=1, brightness=1):
        hsv = colorsys.rgb_to_hsv(*self.rgb)
        result = colorsys.hsv_to_rgb(*(clamp(c * k) for c, k in zip(hsv, (hue, saturation, brightness))))
        return Color(result, self.alpha)

    def mix(self, other, alpha):
        fraction = clamp(alpha)
        return Color(tuple(a * (1 - fraction) + b * fraction for a, b in zip(self.rgb, other.rgb)),
                     self.alpha * (1 - fraction) + other.alpha * fraction)

    def blit(self, other, alpha):
        return Color(other.mix(self, self.alpha * alpha).rgb)


METHODS = {
    "withMultiplied": Color.multiply,
    "withMultipliedBrightnessBy": lambda c, n: c.multiply(brightness=n),
    "withAlphaComponent": lambda c, n: Color(c.rgb, n),
    "withMultipliedAlpha": lambda c, n: Color(c.rgb, clamp(c.alpha * n)),
    "mixedWith": Color.mix,
    "blitOver": Color.blit,
}


@dataclass
class Component:
    name: str
    fields: dict


def read_expression(node, env):
    """Visit data literals, theme constructors, property references and UIColor calls."""
    if isinstance(node, ast.Constant):
        return node.value
    if isinstance(node, ast.Name):
        return env[node.id]
    if isinstance(node, ast.List):
        return [read_expression(item, env) for item in node.elts]
    if isinstance(node, ast.Subscript):
        return read_expression(node.value, env)[read_expression(node.slice, env)]
    if isinstance(node, ast.UnaryOp) and isinstance(node.op, ast.USub):
        return -read_expression(node.operand, env)
    if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Mult):
        return read_expression(node.left, env) * read_expression(node.right, env)
    if isinstance(node, ast.Attribute):
        parent = read_expression(node.value, env)
        if isinstance(parent, Component):
            return parent.fields[node.attr]
        if isinstance(parent, Color) and node.attr in ("alpha", "lightness"):
            return getattr(parent, node.attr)
    if isinstance(node, ast.Call):
        args = [read_expression(arg, env) for arg in node.args]
        kwargs = {arg.arg: read_expression(arg.value, env) for arg in node.keywords}
        if isinstance(node.func, ast.Attribute) and node.func.attr in METHODS:
            return METHODS[node.func.attr](read_expression(node.func.value, env), *args, **kwargs)
        name = ast.unparse(node.func)
        if name == "UIColor":
            return Color.ui(**kwargs)
        if name == "enum_color":
            return f"{args[0]:06x}"
        if name == "defaultBuiltinWallpaper":
            colors = [f"{(c.argb if isinstance(c, Color) else c) & 0xffffff:06x}" for c in kwargs["colors"]]
            colors.insert(1, str(kwargs.get("intensity", env["intensity"])))
            return " ".join([env["slug"], *colors])
        if name.startswith("PresentationTheme") or name == "PresentationInputFieldTheme":
            if name == "PresentationThemeVariableColor" and "color" in kwargs:
                kwargs = dict(withWallpaper=kwargs["color"], withoutWallpaper=kwargs["color"])
            return Component(name, kwargs)
    raise ValueError(f"Unsupported theme expression {ast.dump(node)}")


def expression(source, env):
    # Labelled arguments and shorthand enum references share Python's call AST
    # after these lexical substitutions. There is no eval / exec.
    source = re.sub(r"UIColor\.(white|clear|black)\b", r"enum_\1", source)
    source = source.replace(r".map(\.rgb)", "")
    source = re.sub(r"day \? ([^:]+) : ([^,\n]+)", lambda m: m[1 if env["day"] else 2], source)
    source = re.sub(r"(?<![\w)])\.([a-zA-Z]\w*)", r"enum_\1", source)
    source = re.sub(r"\b(\w+):\s*", r"\1=", source)
    return read_expression(ast.parse(source, mode="eval").body, env)


def make_theme(data, reference):
    factory = data["MakePresentationTheme"].split("public func makeDefaultPresentationTheme(", 1)[1]
    constructor = re.search(rf"case \.{reference}:\s+theme = make(\w+)\((.*)\)", factory)
    body = data[constructor[1]].split(f"public func make{constructor[1]}(", 1)[1].split("\n}")[0]
    day = data["DefaultDayPresentationTheme"]
    env = dict(day="day: true" in constructor[2], preview=False, true=True, false=False, nil=None,
               enum_clear=Color.ui(white=0, alpha=0), enum_white=Color.ui(white=1), enum_black=Color.ui(white=0),
               slug=re.search(r'static let .default. = BuiltinWallpaperData\([\s\S]*?slug: "([\w-]+)"', day)[1],
               intensity=int(re.search(r"func defaultBuiltinWallpaper\(.*intensity: Int32 = (\d+)", day)[1]))
    for key in ("day", "dayClassic", "night", "nightAccent", "light", "dark", "default"):
        env["enum_" + key] = key
    for source in data.values():
        for key, value in re.findall(r"let (default\w+) = (UIColor\(.*?\))\s*\n", source):
            env[key] = expression(value, env)
        for key, value in re.findall(r"let (default\w+GradientColors): \[UIColor\] = (\[[^]]+\])", source):
            env[key] = expression(value, env)
    env["serviceBackgroundColor"] = env["defaultServiceBackgroundColor"]
    # Restrict parsing to assignments in this factory, excluding display metadata.
    statements = body.split("\n", 1)[1].replace("serviceBackgroundColor ?? defaultServiceBackgroundColor", "serviceBackgroundColor")
    statements = re.sub(r"^ +(?:name|index): extendingThemeReference.*$", "", statements, flags=re.M)
    active, pending = True, ""
    for line in statements.splitlines():
        line = line.strip()
        if not line or re.fullmatch(r"let \w+: UIColor", line):
            continue
        if line.startswith("if "):
            active = {"if !day {": lambda: not env["day"], "if day {": lambda: env["day"],
                      "if lightness > 0.7 {": lambda: env["lightness"] > 0.7}[line]()
        elif line == "} else {":
            active = not active
        elif line == "}":
            active = True
        elif active:
            pending += line + "\n"
            if pending.count("(") != pending.count(")") or pending.count("[") != pending.count("]"):
                continue
            if pending.startswith("return "):
                return expression(pending[7:], env)
            assign = re.fullmatch(r"(?:(?:let|var) )?(\w+)(?:: [^=]+)? = (.*)", pending.strip(), re.S)
            if not assign:
                raise ValueError(pending)
            env[assign[1]] = expression(assign[2], env)
            pending = ""
    raise ValueError(f"Missing return for {reference}")


REFERENCES = ("dayClassic", "day", "night", "nightAccent")


def schema(source):
    """Use the encoder's CodingKeys rather than Swift property names."""
    classes = {}
    blocks = re.findall(r"^extension ([\w.]+): (?:@retroactive )?Codable \{(.*?)^\}", source, re.S | re.M)
    for name, block in blocks:
        renames = dict(re.findall(r'case (\w+) = "(\w+)"', block))
        fields = {}
        for line in block.split("func encode(to encoder:")[-1].splitlines():
            match = re.search(r"self\.(\w+)(?:\[\d\])?\)*, (?:forKey: )?\.\x60?(\w+)\x60?\)", line)
            if match:
                field, key = match.groups()
                fields[renames.get(key, key)] = (field, "encodeColor" in line)
        # The decoder accepts additional colors which the encoder omits.
        for field, key in re.findall(r"(\w+): \(?try\?? decodeColor\(values, \.(\w+)", block):
            fields.setdefault(renames.get(key, key), (field, True))
        fallbacks = {}
        for key, target in re.findall(r'decodeColor\(values, \.(\w+), decoder: decoder, fallbackKey: "([^"]+)"', block):
            fallbacks[renames.get(key, key)] = target
        classes[name] = (fields, fallbacks)
    return classes


def serialize(component, classes, path=""):
    colors, fallback_paths = {}, {}
    fields, fallbacks = classes[component.name]
    for key, (field, is_color) in fields.items():
        dest = f"{path}.{key}" if path else key
        value = component.fields.get(field)
        if key in fallbacks:
            fallback_paths[dest] = fallbacks[key].replace(r"\(codingPath)", path)
        if isinstance(value, Component):
            children, inherited = serialize(value, classes, dest)
            colors.update(children)
            fallback_paths.update(inherited)
        elif is_color:
            if isinstance(value, list):
                if key == "bgList":
                    continue
                if not 1 <= len(value) <= 2 or key not in ("bg", "gradientBg"):
                    raise ValueError(f"Unexpected fill for {dest}")
                value = value[0 if key == "bg" else -1]
            if not isinstance(value, Color):
                raise ValueError(f"Missing {component.name}.{field} at {dest}")
            colors[dest] = value.argb
        elif field == "defaultWallpaper":
            colors[dest] = value
    return colors, fallback_paths


def generate(data):
    classes = schema(data["PresentationThemeCodable"])
    palettes = []
    wallpapers = []
    fallbacks = {}
    for reference in REFERENCES:
        values, paths = serialize(make_theme(data, reference), classes)
        wallpapers.append(values.pop("chat.defaultWallpaper"))
        if palettes and palettes[0].keys() != values.keys():
            raise ValueError(f"Variable fields in {reference}: {values.keys() ^ palettes[0].keys()}")
        palettes.append(values)
        fallbacks.update(paths)
    out = ["// Generated by Tools/generate_ios_theme.py. Do not edit.",
           f"// TelegramMessenger/Telegram-iOS @ {REVISION}",
           "// Columns follow PresentationBuiltinThemeReference: " + ", ".join(REFERENCES),
           "pub(super) const WALLPAPERS: [&str; 4] = ["]
    out.extend(f'    "{value}",' for value in wallpapers)
    out.extend(['];', '', '#[rustfmt::skip]', 'pub(super) static COLORS: &[(&str, [u32; 4])] = &['])
    for key in sorted(palettes[0]):
        row = ", ".join(f"0x{p[key]:08x}" for p in palettes)
        out.append(f'    ("{key}", [{row}]),')
    out.extend(['];', '', '#[rustfmt::skip]', 'pub(super) static FALLBACKS: &[(&str, &str)] = &['])
    for key, value in sorted(fallbacks.items()):
        # panelBgNoWallpaper is a decoder-only key in PresentationThemeChatInputPanel.
        if key not in palettes[0] or (value not in palettes[0] and value != "chat.inputPanel.panelBgNoWallpaper"):
            raise ValueError(f"Unknown fallback: {key} -> {value}")
        out.append(f'    ("{key}", "{value}"),')
    out.append('];\n')
    print(f"{len(palettes[0])} colors x {len(REFERENCES)} themes, {len(fallbacks)} fallback paths")
    return "\n".join(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-dir", type=Path, help="use the seven pinned .swift files from this directory")
    parser.add_argument("--check", action="store_true", help="fail if the generated Rust file differs")
    options = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        result = generate(sources(options.source_dir or Path(temp), options.source_dir is None))
    if options.check:
        if result != OUTPUT.read_text(encoding="utf-8"):
            raise SystemExit(f"Regenerate {OUTPUT}")
    else:
        OUTPUT.write_bytes(result.encode("utf-8"))


if __name__ == "__main__":
    main()
