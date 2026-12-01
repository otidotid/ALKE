import com.otidotid.alke.helio.lab.HeartRatePacket;
public final class HeartRatePacketTest {
  static void check(int want, byte... data) { if (HeartRatePacket.bpm(data)!=want) throw new AssertionError("Expected "+want); }
  public static void main(String[] args) {
    check(72,(byte)0,(byte)72);
    check(180,(byte)1,(byte)180,(byte)0);
    check(95,(byte)6,(byte)95);
    check(-1,(byte)4,(byte)95);
    check(-1,(byte)1,(byte)80);
    check(-1,(byte)0,(byte)0);
    check(-1,(byte)0,(byte)255);
    check(-1,(byte)1,(byte)0,(byte)1);
    check(-1);
    System.out.println("All 9 HR parser cases passed.");
  }
}
