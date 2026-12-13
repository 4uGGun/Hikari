// Compiles regex patterns with ICU (the engine behind java.util.regex on Android) and reports errors.
// Input: one pattern per line (UTF-8). A line starting with "i:" is compiled case-insensitively.
#include <stdio.h>
#include <string.h>
#include <unicode/uregex.h>
#include <unicode/ustring.h>
#include <unicode/utypes.h>
int main(int argc, char **argv) {
    FILE *f = fopen(argv[1], "r");
    char line[8192]; int bad = 0, n = 0;
    while (fgets(line, sizeof line, f)) {
        size_t len = strlen(line);
        while (len && (line[len-1] == '\n' || line[len-1] == '\r')) line[--len] = 0;
        if (!len) continue;
        uint32_t flags = 0; char *p = line;
        if (!strncmp(p, "i:", 2)) { flags = UREGEX_CASE_INSENSITIVE; p += 2; }
        UChar buf[8192]; int32_t ulen = 0; UErrorCode st = U_ZERO_ERROR;
        u_strFromUTF8(buf, 8192, &ulen, p, -1, &st);
        if (U_FAILURE(st)) { printf("UTF8 FAIL %s\n", p); bad++; continue; }
        UParseError pe; st = U_ZERO_ERROR;
        URegularExpression *re = uregex_open(buf, ulen, flags, &pe, &st);
        n++;
        if (U_FAILURE(st)) { printf("ERROR %s at offset %d: %s\n", u_errorName(st), pe.offset, p); bad++; }
        else { printf("ok    %s\n", p); uregex_close(re); }
    }
    printf("%d patterns, %d failed\n", n, bad);
    return bad ? 1 : 0;
}
