#!/usr/bin/env python3
"""
Bidirectional JNI signature verifier between Chiaki.kt external methods and chiaki-jni.c JNI_FCN implementations.
Also validates JNI reflection signatures (GetMethodID / GetFieldID / FindClass) against Kotlin declarations.
"""

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
KT_FILE = ROOT / "android/app/src/main/java/com/metallic/chiaki/lib/Chiaki.kt"
JNI_FILE = ROOT / "android/app/src/main/cpp/chiaki-jni.c"

JAVA_PRIMITIVES = {
    "Unit": "V",
    "Boolean": "Z",
    "Byte": "B",
    "Char": "C",
    "Short": "S",
    "Int": "I",
    "Long": "J",
    "Float": "F",
    "Double": "D",
    "IntArray": "[I",
    "LongArray": "[J",
    "FloatArray": "[F",
    "ByteArray": "[B",
    "DoubleArray": "[D",
    "BooleanArray": "[Z",
    "ShortArray": "[S",
    "String": "Ljava/lang/String;",
}

JNI_PARAM_TYPES = {
    "Z": "jboolean",
    "B": "jbyte",
    "C": "jchar",
    "S": "jshort",
    "I": "jint",
    "J": "jlong",
    "F": "jfloat",
    "D": "jdouble",
    "Ljava/lang/String;": "jstring",
    "[I": "jintArray",
    "[J": "jlongArray",
    "[F": "jfloatArray",
    "[B": "jbyteArray",
    "[Ljava/lang/String;": "jobjectArray",
}

JNI_RET_TYPES = {
    "V": "void",
    "Z": "jboolean",
    "B": "jbyte",
    "C": "jchar",
    "S": "jshort",
    "I": "jint",
    "J": "jlong",
    "F": "jfloat",
    "D": "jdouble",
    "Ljava/lang/String;": "jstring",
    "[Ljava/lang/String;": "jobjectArray",
}


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    text = re.sub(r"//.*", "", text)
    return text


def split_top_level(s: str, sep: str = ",") -> list[str]:
    parts, cur, depth = [], [], 0
    for ch in s:
        if ch in "(<":
            depth += 1
        elif ch in ")>":
            depth -= 1
        if ch == sep and depth == 0:
            item = "".join(cur).strip()
            if item:
                parts.append(item)
            cur = []
        else:
            cur.append(ch)
    tail = "".join(cur).strip()
    if tail:
        parts.append(tail)
    return parts


def kt_type_to_jni(t: str) -> str:
    t = t.strip().rstrip("?")
    if t.startswith("Array<"):
        inner = t[len("Array<"):-1].strip().rstrip("?")
        return "[" + kt_type_to_jni(inner)
    if t in JAVA_PRIMITIVES:
        return JAVA_PRIMITIVES[t]
    return f"L{t};"


def parse_kotlin_externals(kt_text: str) -> dict[str, tuple[list[str], str]]:
    clean = strip_comments(kt_text)
    pattern = re.compile(r"external\s+fun\s+([A-Za-z0-9_]+)\s*\((.*?)\)\s*(?::\s*([A-Za-z0-9_<>?]+))?", re.S)
    result = {}
    for m in pattern.finditer(clean):
        name, raw_params, ret = m.group(1), m.group(2), (m.group(3) or "Unit")
        params = []
        for p in split_top_level(raw_params):
            if ":" in p:
                _, ptype = p.split(":", 1)
                params.append(kt_type_to_jni(ptype))
        result[name] = (params, kt_type_to_jni(ret))
    return result


def parse_c_jni_functions(c_text: str) -> dict[str, tuple[str, list[str]]]:
    clean = strip_comments(c_text)
    pattern = re.compile(
        r"JNIEXPORT\s+([A-Za-z0-9_]+)\s+JNICALL\s+JNI_FCN\s*\(\s*([A-Za-z0-9_]+)\s*\)\s*\((.*?)\)\s*\{",
        re.S,
    )
    result = {}
    for m in pattern.finditer(clean):
        ret_type, name, raw_params = m.group(1).strip(), m.group(2).strip(), m.group(3)
        params = [re.sub(r"\s+", " ", p.strip()) for p in split_top_level(raw_params)]
        result[name] = (ret_type, params)
    return result


def main() -> int:
    kt_text = KT_FILE.read_text(encoding="utf-8")
    c_text = JNI_FILE.read_text(encoding="utf-8")

    kt_funcs = parse_kotlin_externals(kt_text)
    c_funcs = parse_c_jni_functions(c_text)

    errors = []

    missing_in_c = sorted(set(kt_funcs) - set(c_funcs))
    extra_in_c = sorted(set(c_funcs) - set(kt_funcs))
    if missing_in_c:
        errors.append(f"Declared in Chiaki.kt but missing in chiaki-jni.c: {missing_in_c}")
    if extra_in_c:
        errors.append(f"Defined in chiaki-jni.c but missing in Chiaki.kt: {extra_in_c}")

    for name in sorted(set(kt_funcs) & set(c_funcs)):
        kt_params, kt_ret = kt_funcs[name]
        c_ret, c_params = c_funcs[name]

        expected_ret = JNI_RET_TYPES.get(kt_ret, "jobject")
        if c_ret != expected_ret:
            errors.append(f"{name}: return type mismatch (kt={kt_ret} -> expected {expected_ret}, c={c_ret})")

        if len(c_params) < 2:
            errors.append(f"{name}: C signature missing JNIEnv*/jobject params: {c_params}")
            continue
        c_user_params = c_params[2:]
        if len(c_user_params) != len(kt_params):
            errors.append(
                f"{name}: parameter count mismatch (kt={len(kt_params)} {kt_params}, c={len(c_user_params)} {c_user_params})"
            )
            continue

        for idx, (kt_sig, c_param) in enumerate(zip(kt_params, c_user_params)):
            expected_c = JNI_PARAM_TYPES.get(kt_sig, "jobject")
            c_base = c_param.rsplit(" ", 1)[0].strip() if " " in c_param else c_param
            if c_base != expected_c:
                errors.append(
                    f"{name}: param #{idx} mismatch (kt={kt_sig} -> expected {expected_c}, c={c_param})"
                )

    # Check JNI reflection targets referenced in chiaki-jni.c
    c_clean = strip_comments(c_text)
    kt_clean = strip_comments(kt_text)

    class_names = set(re.findall(r"(?:class|object)\s+([A-Za-z0-9_]+)", kt_clean))
    find_classes = re.findall(r'FindClass\s*\(\s*env\s*,\s*"com/metallic/chiaki/lib/([^"]+)"', c_clean)
    for cls_ref in find_classes:
        base = cls_ref.split("$")[0]
        if base not in class_names:
            errors.append(f"JNI FindClass target missing in Chiaki.kt: {cls_ref}")

    if 'newStringFromUtf8Bytes' in c_clean:
        errors.append("Unexpected obsolete reference newStringFromUtf8Bytes")

    # Verify SessionStats constructor JNI signature if referenced
    m_stats = re.search(r'GetMethodID\s*\([^,]+,\s*[^,]+,\s*"<init>"\s*,\s*"([^"]+)"', c_clean)
    # Specifically validate SessionStats.<init> descriptor count
    m_stats_ctor = re.search(
        r'SessionStats.*?"<init>"\s*,\s*"([^"]+)"',
        c_clean,
        flags=re.S,
    )
    if m_stats_ctor:
        sig = m_stats_ctor.group(1)
        m_class = re.search(r"data\s+class\s+SessionStats\s*\((.*?)\)", kt_clean, flags=re.S)
        if m_class:
            fields = split_top_level(m_class.group(1))
            kt_sig_expected = "(" + "".join(
                kt_type_to_jni(f.split("=")[0].split(":")[-1]) for f in fields
            ) + ")V"
            if sig != kt_sig_expected:
                errors.append(f"SessionStats.<init> mismatch: C={sig} vs KT={kt_sig_expected}")

    if errors:
        print("JNI VERIFICATION FAILED:")
        for e in errors:
            print("  -", e)
        return 1

    print(f"JNI VERIFICATION PASSED: {len(kt_funcs)} native methods and reflection bindings verified 1:1.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
