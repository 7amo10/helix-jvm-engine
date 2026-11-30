package com.helix.core.polyglot;

import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Zero-copy binding and result conversion helpers for Truffle Polyglot contexts.
 * <p>
 * Primitive values and {@link String}s are passed directly; primitive arrays and collections
 * are exposed via {@link ProxyArray} and {@link ProxyObject} adapters so guest languages can
 * read elements directly without JSON serialization or host reflection ({@code HostAccess.NONE}).
 */
final class PolyglotBindings {

    private PolyglotBindings() {
    }

    static Object toPolyglotValue(String language, Object value) {
        if (value == null
                || value instanceof Boolean
                || value instanceof Byte
                || value instanceof Short
                || value instanceof Integer
                || value instanceof Long
                || value instanceof Float
                || value instanceof Double
                || value instanceof String
                || value instanceof Character
                || value instanceof Value) {
            return value;
        }
        if (value instanceof double[] doubles) {
            return new DoubleArrayProxy(doubles);
        }
        if (value instanceof int[] ints) {
            return new IntArrayProxy(ints);
        }
        if (value instanceof long[] longs) {
            return new LongArrayProxy(longs);
        }
        if (value instanceof float[] floats) {
            return new FloatArrayProxy(floats);
        }
        if (value instanceof boolean[] booleans) {
            return new BooleanArrayProxy(booleans);
        }
        if (value instanceof Object[] objects) {
            return new ObjectArrayProxy(language, objects);
        }
        if (value instanceof List<?> list) {
            return new ListProxy(language, list);
        }
        if (value instanceof Map<?, ?> map) {
            return new MapProxy(language, map);
        }
        throw new PolyglotSandboxViolationException(
                language,
                "HOST_REFLECTION",
                "Host object of type '" + value.getClass().getName()
                        + "' cannot be exposed to sandboxed guest context");
    }

    static Object toJavaValue(Value value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isNumber()) {
            if (value.fitsInInt()) {
                return value.asInt();
            }
            if (value.fitsInLong()) {
                return value.asLong();
            }
            if (value.fitsInDouble()) {
                return value.asDouble();
            }
        }
        if (value.isString()) {
            return value.asString();
        }
        if (value.hasArrayElements()) {
            long size = value.getArraySize();
            List<Object> list = new ArrayList<>((int) Math.min(size, Integer.MAX_VALUE));
            for (long i = 0; i < size; i++) {
                list.add(toJavaValue(value.getArrayElement(i)));
            }
            return list;
        }
        if (value.hasMembers()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (String key : value.getMemberKeys()) {
                map.put(key, toJavaValue(value.getMember(key)));
            }
            return map;
        }
        return value.toString();
    }

    private static final class DoubleArrayProxy implements ProxyArray {
        private final double[] array;

        private DoubleArrayProxy(double[] array) {
            this.array = array;
        }

        @Override
        public Object get(long index) {
            return array[(int) index];
        }

        @Override
        public void set(long index, Value value) {
            array[(int) index] = value.asDouble();
        }

        @Override
        public long getSize() {
            return array.length;
        }
    }

    private static final class IntArrayProxy implements ProxyArray {
        private final int[] array;

        private IntArrayProxy(int[] array) {
            this.array = array;
        }

        @Override
        public Object get(long index) {
            return array[(int) index];
        }

        @Override
        public void set(long index, Value value) {
            array[(int) index] = value.asInt();
        }

        @Override
        public long getSize() {
            return array.length;
        }
    }

    private static final class LongArrayProxy implements ProxyArray {
        private final long[] array;

        private LongArrayProxy(long[] array) {
            this.array = array;
        }

        @Override
        public Object get(long index) {
            return array[(int) index];
        }

        @Override
        public void set(long index, Value value) {
            array[(int) index] = value.asLong();
        }

        @Override
        public long getSize() {
            return array.length;
        }
    }

    private static final class FloatArrayProxy implements ProxyArray {
        private final float[] array;

        private FloatArrayProxy(float[] array) {
            this.array = array;
        }

        @Override
        public Object get(long index) {
            return (double) array[(int) index];
        }

        @Override
        public void set(long index, Value value) {
            array[(int) index] = value.asFloat();
        }

        @Override
        public long getSize() {
            return array.length;
        }
    }

    private static final class BooleanArrayProxy implements ProxyArray {
        private final boolean[] array;

        private BooleanArrayProxy(boolean[] array) {
            this.array = array;
        }

        @Override
        public Object get(long index) {
            return array[(int) index];
        }

        @Override
        public void set(long index, Value value) {
            array[(int) index] = value.asBoolean();
        }

        @Override
        public long getSize() {
            return array.length;
        }
    }

    private static final class ObjectArrayProxy implements ProxyArray {
        private final String language;
        private final Object[] array;

        private ObjectArrayProxy(String language, Object[] array) {
            this.language = language;
            this.array = array;
        }

        @Override
        public Object get(long index) {
            return toPolyglotValue(language, array[(int) index]);
        }

        @Override
        public void set(long index, Value value) {
            array[(int) index] = toJavaValue(value);
        }

        @Override
        public long getSize() {
            return array.length;
        }
    }

    private static final class ListProxy implements ProxyArray {
        private final String language;
        private final List<?> list;

        private ListProxy(String language, List<?> list) {
            this.language = language;
            this.list = list;
        }

        @Override
        public Object get(long index) {
            return toPolyglotValue(language, list.get((int) index));
        }

        @Override
        public void set(long index, Value value) {
            throw new UnsupportedOperationException("Bound host list is read-only");
        }

        @Override
        public long getSize() {
            return list.size();
        }
    }

    private static final class MapProxy implements ProxyObject {
        private final String language;
        private final Map<?, ?> map;

        private MapProxy(String language, Map<?, ?> map) {
            this.language = language;
            this.map = map;
        }

        @Override
        public Object getMember(String key) {
            return toPolyglotValue(language, map.get(key));
        }

        @Override
        public Object getMemberKeys() {
            return map.keySet().stream().map(String::valueOf).toArray(String[]::new);
        }

        @Override
        public boolean hasMember(String key) {
            return map.containsKey(key);
        }

        @Override
        public void putMember(String key, Value value) {
            throw new UnsupportedOperationException("Bound host map is read-only");
        }
    }
}
