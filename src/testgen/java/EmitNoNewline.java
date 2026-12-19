/** Test-only process that writes a very long line without a trailing newline, then waits. */
public final class EmitNoNewline {
    public static void main(String[] args) throws Exception {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < 40000; i++) line.append('x');
        System.out.print(line);
        System.out.flush();
        Thread.sleep(30_000L);
    }
}
