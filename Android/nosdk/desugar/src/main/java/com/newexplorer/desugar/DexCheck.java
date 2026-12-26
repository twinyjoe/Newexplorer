package com.newexplorer.desugar;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads the finished APK and looks for what a phone doesn't have.
 *
 * <p>The tests run on a computer's Java, which has more than Android. So this goes through every class, method and field
 * that the APK's code names. Each has to be in the APK itself or in the list of what Android has.
 */
public final class DexCheck {
    private static final class Defined {
        String parent;
        final List<String> interfaces = new ArrayList<>();
        final Set<String> members = new LinkedHashSet<>();
    }

    private final Map<String, Defined> classes = new HashMap<>();
    /** Every member that the code names, with the class it names it on. */
    private final Set<String[]> named = new LinkedHashSet<>();
    private final Set<String> types = new TreeSet<>();
    private final List<String> problems = new ArrayList<>();

    /** With an APK alone, prints what it needs of Android. With the list too, checks it. */
    public static void main(String[] args) throws IOException {
        DexCheck check = new DexCheck();
        try (ZipFile apk = new ZipFile(args[0])) {
            for (ZipEntry entry : Collections.list(apk.entries())) {
                if (!entry.getName().matches("classes\\d*\\.dex")) continue;
                try (InputStream in = apk.getInputStream(entry)) {
                    check.read(entry.getName(), Desugar.read(in));
                }
            }
        }
        Set<String> needs = check.needs();
        if (args.length == 1) {
            needs.forEach(System.out::println);
            return;
        }
        int oldest = Integer.parseInt(args[2]);
        List<String> problems = check.compare(needs, Files.readAllLines(Paths.get(args[1]), StandardCharsets.UTF_8), oldest);
        if (!problems.isEmpty()) {
            problems.forEach(System.err::println);
            System.err.println(problems.size() + " things in this APK would crash on a phone. See nosdk/api/README.md.");
            System.exit(1);
        }
        System.out.println("All " + needs.size() + " things this APK needs are in Android " + oldest + ", or behind a check. No invoke-custom.");
    }

    List<String> compare(Set<String> needs, List<String> list, int oldest) {
        Map<String, Integer> since = new HashMap<>();
        Set<String> allowed = new LinkedHashSet<>();
        for (String line : list) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            // "26 what", or "31 ! what" for something that the code asks for only where it exists.
            String[] parts = line.split(" ");
            String what = parts[parts.length - 1];
            since.put(what, Integer.parseInt(parts[0]));
            if (parts[1].equals("!")) allowed.add(what);
        }
        List<String> found = new ArrayList<>(problems);
        for (String need : needs) {
            Integer level = since.get(need);
            if (level == null) found.add("Not in the list of what Android has: " + need);
            else if (level > oldest && !allowed.contains(need)) found.add("Only since Android's API " + level + ": " + need);
        }
        return found;
    }

    // MARK: What the APK needs

    Set<String> needs() {
        Set<String> out = new TreeSet<>();
        for (String type : types) if (!classes.containsKey(type)) out.add(type);
        for (String[] ref : named) {
            String owner = ref[0];
            // An array has the methods of an object.
            if (owner.startsWith("[")) continue;
            Set<String> outside = new TreeSet<>();
            if (find(owner, ref[1], outside, new LinkedHashSet<>())) continue;
            if (outside.isEmpty()) problems.add("Nothing in the APK has " + owner + "." + ref[1]);
            else if (outside.size() == 1) out.add(outside.iterator().next() + "." + ref[1]);
            else out.add(String.join("|", outside) + "." + ref[1]);
        }
        return out;
    }

    /** True if the APK has the member. Otherwise [outside] gets the classes of Android where it can come from. */
    private boolean find(String owner, String member, Set<String> outside, Set<String> seen) {
        if (!seen.add(owner)) return false;
        Defined defined = classes.get(owner);
        if (defined == null) {
            outside.add(owner);
            return false;
        }
        if (defined.members.contains(member)) return true;
        if (find(defined.parent, member, outside, seen)) return true;
        for (String one : defined.interfaces) if (find(one, member, outside, seen)) return true;
        return false;
    }

    // MARK: The DEX format, https://source.android.com/docs/core/runtime/dex-format

    void read(String file, byte[] bytes) {
        ByteBuffer dex = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        String[] strings = new String[dex.getInt(56)];
        for (int i = 0; i < strings.length; i++) strings[i] = string(dex, dex.getInt(dex.getInt(60) + 4 * i));
        String[] typeNames = new String[dex.getInt(64)];
        for (int i = 0; i < typeNames.length; i++) typeNames[i] = strings[dex.getInt(dex.getInt(68) + 4 * i)];
        String[] shapes = new String[dex.getInt(72)];
        for (int i = 0; i < shapes.length; i++) {
            int at = dex.getInt(76) + 12 * i;
            shapes[i] = "(" + String.join("", list(dex, dex.getInt(at + 8), typeNames)) + ")" + typeNames[dex.getInt(at + 4)];
        }
        String[][] fields = new String[dex.getInt(80)][];
        for (int i = 0; i < fields.length; i++) {
            int at = dex.getInt(84) + 8 * i;
            fields[i] = new String[] {name(typeNames[dex.getShort(at) & 0xffff]), strings[dex.getInt(at + 4)] + ":" + typeNames[dex.getShort(at + 2) & 0xffff]};
        }
        String[][] methods = new String[dex.getInt(88)][];
        for (int i = 0; i < methods.length; i++) {
            int at = dex.getInt(92) + 8 * i;
            methods[i] = new String[] {name(typeNames[dex.getShort(at) & 0xffff]), strings[dex.getInt(at + 4)] + shapes[dex.getShort(at + 2) & 0xffff]};
        }
        Collections.addAll(named, fields);
        Collections.addAll(named, methods);
        for (String type : typeNames) {
            String inside = type.replaceFirst("^\\[+", "");
            if (inside.startsWith("L")) types.add(name(inside));
        }
        for (int i = 0; i < dex.getInt(96); i++) {
            int at = dex.getInt(100) + 32 * i;
            Defined defined = new Defined();
            classes.put(name(typeNames[dex.getInt(at)]), defined);
            defined.parent = name(typeNames[dex.getInt(at + 8)]);
            for (String one : list(dex, dex.getInt(at + 12), typeNames)) defined.interfaces.add(name(one));
            int data = dex.getInt(at + 24);
            if (data == 0) continue;
            dex.position(data);
            int statics = number(dex);
            int instance = number(dex);
            int direct = number(dex);
            int virtual = number(dex);
            for (int size : new int[] {statics, instance}) {
                for (int n = 0, index = 0; n < size; n++) {
                    index += number(dex);
                    number(dex);
                    defined.members.add(fields[index][1]);
                }
            }
            for (int size : new int[] {direct, virtual}) {
                for (int n = 0, index = 0; n < size; n++) {
                    index += number(dex);
                    number(dex);
                    number(dex);
                    defined.members.add(methods[index][1]);
                }
            }
        }
        int map = dex.getInt(52);
        for (int i = 0; i < dex.getInt(map); i++) {
            int kind = dex.getShort(map + 4 + 12 * i);
            int count = dex.getInt(map + 8 + 12 * i);
            // These two exist only for invoke-custom and for loading a method handle.
            if (kind == 7) problems.add(file + " has " + count + " calls with invoke-custom. Android can't make lambdas from them.");
            if (kind == 8) problems.add(file + " has " + count + " method handles.");
        }
    }

    private static String name(String type) {
        return type.startsWith("L") ? type.substring(1, type.length() - 1) : type;
    }

    private static List<String> list(ByteBuffer dex, int at, String[] types) {
        List<String> out = new ArrayList<>();
        if (at != 0) for (int i = 0; i < dex.getInt(at); i++) out.add(types[dex.getShort(at + 4 + 2 * i) & 0xffff]);
        return out;
    }

    private static int number(ByteBuffer dex) {
        int out = 0;
        for (int shift = 0; ; shift += 7) {
            int part = dex.get();
            out |= (part & 0x7f) << shift;
            if (part >= 0) return out;
        }
    }

    /** Names are what matters here, and those are plain UTF-8. */
    private static String string(ByteBuffer dex, int at) {
        dex.position(at);
        number(dex);
        int start = dex.position();
        int end = start;
        while (dex.get(end) != 0) end++;
        return new String(dex.array(), start, end - start, StandardCharsets.UTF_8);
    }
}
