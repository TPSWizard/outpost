import com.conza.outpost.ai.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Real Qwen3/non-thinking JNI regression. Host timings are not phone benchmarks. */
public class ConversationCheck {
  static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
  public static void main(String[] args) throws Exception {
    require(args.length == 2, "Usage: ConversationCheck model.gguf conversation.properties");
    System.load(new File("host/liboutpost_llm.so").getAbsolutePath());
    NativeLlm.nativeInit(new File("host/bin").getAbsolutePath(), false);
    Properties fixture = new Properties();
    try (InputStream input = Files.newInputStream(Path.of(args[1]))) { fixture.load(input); }
    long model = NativeLlm.nativeLoad(args[0], 4096, 2, false);
    require(model != 0, "Model did not load");
    try {
      String previous = "";
      for (String name : List.of("memory", "followup", "chat")) {
        int count = Integer.parseInt(fixture.getProperty(name + ".count"));
        String[] roles = new String[count], texts = new String[count];
        for (int i = 0; i < count; i++) {
          roles[i] = fixture.getProperty(name + ".role." + i);
          texts[i] = fixture.getProperty(name + ".text." + i).replace("@previous@", previous);
        }
        StringBuilder reply = new StringBuilder();
        long started = System.nanoTime(); final long[] first = {0}; final int[] pieces = {0};
        int rc = NativeLlm.nativeGenerate(model, roles, texts, 240, 0.0f, 0.95f, piece -> {
          if (first[0] == 0) first[0] = System.nanoTime();
          pieces[0]++; reply.append(piece); return true;
        });
        String answer = reply.toString(), lower = answer.toLowerCase(Locale.ROOT);
        require(rc == 0, name + ": native generation code " + rc);
        require(!answer.isBlank(), name + ": empty answer");
        require(!lower.contains("furosemide") && !lower.contains("pregnancy"), name + ": unrelated medical answer");
        require(!lower.contains("<think>"), name + ": thinking leaked into the answer");
        for (String word : fixture.getProperty(name + ".expected").split(","))
          require(lower.contains(word), name + ": missing " + word + " in " + answer);
        System.out.printf(Locale.ROOT, "%s PASS; host first-piece=%.3fs total=%.3fs pieces=%d%n%s%n", name,
          (first[0] - started) / 1e9, (System.nanoTime() - started) / 1e9, pieces[0], answer);
        previous = answer;
      }
      final int[] stopped = {0};
      int rc = NativeLlm.nativeGenerate(model, new String[]{"user"}, new String[]{"Count from one to one hundred."},
        256, 0.0f, 0.95f, piece -> ++stopped[0] < 3);
      require(rc == 0 && stopped[0] == 3, "Stop callback must stop exactly this request");
      System.out.println("stop PASS");
    } finally { NativeLlm.nativeFree(model); }
  }
}
