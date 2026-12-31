package com.group_finity.mascot.linux;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Start an isolated helper with the same runtime and classpath as NeuroPet. */
public final class LinuxHelper {
    private LinuxHelper() {}

    public static ProcessBuilder launch(Class<?> main, String... arguments) {
        List<String> command = new ArrayList<>(Arrays.asList(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"), main.getName()));
        command.addAll(Arrays.asList(arguments));
        return new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);
    }

    public static void send(String line) {
        System.out.println(line);
        System.out.flush();
    }
}
