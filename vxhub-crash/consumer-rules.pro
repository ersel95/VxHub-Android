# The type of an exception is the title of its crash group: a name that changes with every build would split the group.
-keepnames class * extends java.lang.Throwable
