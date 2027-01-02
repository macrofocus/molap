/*
 * Copyright (c) 2027 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * A column of more than 2 GiB of text read at once, which crashed until 2027.1.0. Takes some 5 GB of memory:
 * cc large_text.c -I../../../include -L<lib> -lmolap -Wl,-rpath,<lib> && ./a.out
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "molap.h"

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "FAILED %s: %s\n", #x, molap_last_error() ? molap_last_error() : ""); return 1; } } while (0)

#define MIB (1 << 20)

/* A frame of [rows] values of 1 MiB read as text, each compared, with the 0 at the end */
static int check(int rows) {
    int32_t *n = malloc(rows * sizeof(int32_t));
    for (int i = 0; i < rows; i++) n[i] = i;
    molap_builder *b = molap_builder_new(rows);
    CHECK(molap_builder_add_i32(b, "n", n, NULL) == 0);
    molap_frame *numbers = molap_builder_finish(b);
    free(n);
    CHECK(numbers != NULL);

    char *expression = malloc(MIB + 3);
    memset(expression, 'x', MIB + 2);
    expression[0] = expression[MIB + 1] = '\'';
    expression[MIB + 2] = 0;
    molap_frame *texts = molap_with_column(numbers, "t", expression);
    CHECK(texts != NULL);

    int64_t *offsets = malloc((rows + 1) * sizeof(int64_t));
    uint8_t *valid = malloc(rows);
    char *text = molap_column_str(texts, "t", offsets, valid);
    CHECK(text != NULL);
    for (int i = 0; i < rows; i++) {
        CHECK(valid[i] == 1 && offsets[i] == (int64_t) i * MIB);
        CHECK(memcmp(text + offsets[i], expression + 1, MIB) == 0);
    }
    CHECK(offsets[rows] == (int64_t) rows * MIB && text[offsets[rows]] == 0);
    printf("ok, %lld bytes of text\n", (long long) offsets[rows]);
    fflush(stdout);

    molap_string_free(text);
    molap_free(texts);
    molap_free(numbers);
    free(valid);
    free(offsets);
    free(expression);
    return 0;
}

int main(void) {
    /* below 2 GiB, then 2 GiB exactly: the first length that is not an Int */
    return check(2047) || check(2048);
}
