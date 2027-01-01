package com.group_finity.mascot.script;

public class ScriptFilter {
    public static boolean exposeToScripts(String className) {
        return className.startsWith("com.group_finity.mascot");
    }
}
