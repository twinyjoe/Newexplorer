package com.newexplorer.desugar;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import org.junit.Test;

public class DexCheckTest {
    private static List<String> check(String... needs) {
        List<String> list = Arrays.asList("# a note", "26 java/lang/String", "31 java/lang/String.strip()V", "31 ! android/app/New.look()V");
        return new DexCheck().compare(new TreeSet<>(Arrays.asList(needs)), list, 26);
    }

    @Test
    public void takesWhatAndroidHas() {
        assertEquals(0, check("java/lang/String", "android/app/New.look()V").size());
    }

    @Test
    public void refusesWhatIsNewerOrUnknown() {
        assertEquals(
            Arrays.asList("Only since Android's API 31: java/lang/String.strip()V", "Not in the list of what Android has: java/rmi/Remote"),
            check("java/rmi/Remote", "java/lang/String.strip()V"));
    }
}
