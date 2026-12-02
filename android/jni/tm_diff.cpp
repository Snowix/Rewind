// Rewind · arm64-v8a native replay diff
//
// Computes the character-level difference between two consecutive text
// snapshots and returns escaped HTML for the replay screen. Working directly
// on UTF-16 code units (grouped into code points) avoids any lossy UTF-8
// conversion for CJK text and emoji.
//
// This library is the reason the APK ships an arm64-v8a slice at all.

#include <jni.h>
#include <cstdint>
#include <cstddef>
#include <vector>
#include <algorithm>

namespace {

struct Ch {
    uint32_t cp;
    jsize start;
    jsize len;
};

std::vector<jchar> charsOf(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    jsize n = env->GetStringLength(s);
    std::vector<jchar> buf(n > 0 ? n : 0);
    if (n > 0) env->GetStringRegion(s, 0, n, buf.data());
    return buf;
}

std::vector<Ch> group(const std::vector<jchar> &buf) {
    std::vector<Ch> out;
    for (jsize i = 0; i < static_cast<jsize>(buf.size()); ++i) {
        uint32_t cp = buf[i];
        jsize len = 1;
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < static_cast<jsize>(buf.size())) {
            uint32_t lo = buf[i + 1];
            if (lo >= 0xDC00 && lo <= 0xDFFF) {
                cp = 0x10000u + ((cp - 0xD800u) << 10) + (lo - 0xDC00u);
                len = 2;
            }
        }
        out.push_back(Ch{cp, i, len});
        i += len - 1;
    }
    return out;
}

void ascii(std::vector<jchar> &out, const char *s) {
    while (*s) out.push_back(static_cast<jchar>(static_cast<unsigned char>(*s++)));
}

void raw(std::vector<jchar> &out, const std::vector<jchar> &src, const Ch &ch) {
    for (jsize k = 0; k < ch.len; ++k) out.push_back(src[ch.start + k]);
}

void escaped(std::vector<jchar> &out, const std::vector<jchar> &src, const Ch &ch) {
    switch (ch.cp) {
        case '&':  ascii(out, "&amp;");  return;
        case '<':  ascii(out, "&lt;");   return;
        case '>':  ascii(out, "&gt;");   return;
        case '"':  ascii(out, "&quot;"); return;
        case '\'': ascii(out, "&#39;");  return;
        default:   raw(out, src, ch);    return;
    }
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_app_rewind_tm_NativeDiff_diffHtml(JNIEnv *env, jclass, jstring jPrev, jstring jCur) {
    std::vector<jchar> prevBuf = charsOf(env, jPrev);
    std::vector<jchar> curBuf = charsOf(env, jCur);
    std::vector<Ch> a = group(prevBuf);
    std::vector<Ch> b = group(curBuf);

    const size_t n = a.size(), m = b.size();
    std::vector<uint8_t> isNew(m, 0);

    // LCS with a bounded DP table; fall back to common-prefix on huge inputs.
    if (n * m <= 1000000ULL && n > 0 && m > 0) {
        std::vector<uint32_t> dp((n + 1) * (m + 1), 0);
        const size_t w = m + 1;
        for (size_t i = 1; i <= n; ++i) {
            for (size_t j = 1; j <= m; ++j) {
                dp[i * w + j] = (a[i - 1].cp == b[j - 1].cp)
                        ? dp[(i - 1) * w + (j - 1)] + 1
                        : std::max(dp[(i - 1) * w + j], dp[i * w + (j - 1)]);
            }
        }
        size_t i = n, j = m;
        while (i > 0 && j > 0) {
            if (a[i - 1].cp == b[j - 1].cp) { --i; --j; }
            else if (dp[(i - 1) * w + j] >= dp[i * w + (j - 1)]) { --i; }
            else { isNew[j - 1] = 1; --j; }
        }
        while (j > 0) { isNew[j - 1] = 1; --j; }
    } else {
        size_t p = 0;
        while (p < n && p < m && a[p].cp == b[p].cp) ++p;
        for (size_t j = p; j < m; ++j) isNew[j] = 1;
    }

    std::vector<jchar> out;
    out.reserve(curBuf.size() + 64);
    bool inSpan = false;
    for (size_t j = 0; j < m; ++j) {
        if (isNew[j] && !inSpan) { ascii(out, "<span class=\"diff\">"); inSpan = true; }
        if (!isNew[j] && inSpan) { ascii(out, "</span>"); inSpan = false; }
        escaped(out, curBuf, b[j]);
    }
    if (inSpan) ascii(out, "</span>");

    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_rewind_tm_NativeDiff_nativeInfo(JNIEnv *env, jclass) {
    const char *s = "tmdiff 1.0 / arm64-v8a / LCS replay diff";
    std::vector<jchar> v;
    ascii(v, s);
    return env->NewString(v.data(), static_cast<jsize>(v.size()));
}
