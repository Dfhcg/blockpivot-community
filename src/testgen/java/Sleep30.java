/** Test-only process that simply stays alive for a bounded period. */
public final class Sleep30 {
    public static void main(String[] args) throws Exception {
        Thread.sleep(30_000L);
    }
}
