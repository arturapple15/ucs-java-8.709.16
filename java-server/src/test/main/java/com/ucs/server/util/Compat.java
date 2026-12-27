package com.ucs.server.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Java 9+ collection/range helpers for Android 9 (API 28) and Android 12 (API 31). */
public final class Compat {
    private Compat() {
    }

    @SafeVarargs
    public static <E> List<E> listOf(E... elements) {
        return elements.length == 0
                ? Collections.emptyList()
                : Collections.unmodifiableList(Arrays.asList(elements));
    }

    @SafeVarargs
    public static <E> Set<E> setOf(E... elements) {
        return elements.length == 0
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(elements)));
    }

    public static <K, V> Map<K, V> mapOf() {
        return Collections.emptyMap();
    }

    public static <E> List<E> copyList(Collection<? extends E> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }

    public static <K, V> Map<K, V> copyMap(Map<? extends K, ? extends V> values) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public static int checkFromIndexSize(int fromIndex, int size, int length) {
        if ((length | fromIndex | size) < 0 || size > length - fromIndex) {
            throw new IndexOutOfBoundsException("Range [" + fromIndex + ", " + fromIndex + " + "
                    + size + ") out of bounds for length " + length);
        }
        return fromIndex;
    }
}
