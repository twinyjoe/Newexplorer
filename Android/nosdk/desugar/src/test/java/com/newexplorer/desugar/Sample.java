package com.newexplorer.desugar;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/** Every kind of lambda. Its own answers with and without the rewriting have to be the same. */
public class Sample extends ArrayList<String> implements Supplier<List<Object>> {
    interface Says {
        String say(String name);

        static Says loud() {
            return name -> name.toUpperCase();
        }

        default Says twice() {
            return name -> say(say(name));
        }
    }

    interface Copies<T extends Number> {
        T copy(T value);
    }

    interface CopiesWhole extends Copies<Integer> {
        Integer copy(Integer value);
    }

    private final String secret = "s";

    private String join(String a, long b, double c) {
        return secret + a + b + c;
    }

    @Override
    public String toString() {
        return "child";
    }

    private static long half(long value) {
        return value / 2;
    }

    @Override
    public List<Object> get() {
        List<Object> out = new ArrayList<>();
        long big = 1L << 40;
        double part = 0.5;
        Function<String, String> own = word -> join(word, big, part);
        out.add(own.apply("x"));
        Supplier<String> parent = super::toString;
        add("inside");
        out.add(parent.get());
        IntFunction<int[]> array = int[]::new;
        out.add(array.apply(3).length);
        Function<String, StringBuilder> fresh = StringBuilder::new;
        out.add(fresh.apply("new").reverse().toString());
        ToLongFunction<Integer> widened = Integer::intValue;
        out.add(widened.applyAsLong(7));
        Function<Integer, Long> boxed = value -> half(value);
        out.add(boxed.apply(9));
        BiFunction<Long, Long, Integer> compared = Long::compare;
        out.add(compared.apply(3L, 2L));
        // A protected method of a parent in another package.
        Runnable shorter = () -> removeRange(0, 1);
        java.util.function.BiConsumer<Integer, Integer> inherited = this::removeRange;
        shorter.run();
        inherited.accept(0, 0);
        add("inside");
        Runnable dropped = () -> add("dropped");
        dropped.run();
        Runnable[] wide = {() -> half(8)};
        wide[0].run();
        out.add(size());
        out.add(Says.loud().twice().say("a"));
        Comparator<String> kept = (Comparator<String> & Serializable) (a, b) -> b.compareTo(a);
        out.add(kept.compare("a", "b"));
        out.add(kept instanceof Serializable);
        CopiesWhole whole = value -> value + 1;
        Copies<Integer> general = whole;
        out.add(general.copy(1));
        out.add(whole.copy(2));
        Supplier<Supplier<String>> nested = () -> () -> secret + big;
        out.add(nested.get().get());
        out.add(getClass().getSuperclass().getSimpleName());
        out.add(half(big));
        return out;
    }
}
