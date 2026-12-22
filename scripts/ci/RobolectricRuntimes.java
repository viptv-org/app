import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.robolectric.internal.dependency.MavenDependencyResolver;
import org.robolectric.pluginapi.Sdk;
import org.robolectric.plugins.DefaultSdkProvider;

public class RobolectricRuntimes {
  public static void main(String[] args) {
    // Robolectric's fetcher keeps non-daemon pool threads and reports a refused download as
    // AssertionError, so main catches everything and exits itself.
    try {
      List<String> jars = resolve(List.of(args).subList(1, args.length));
      Files.writeString(Path.of(args[0]), String.join("\n", jars) + "\n");
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }

  private static List<String> resolve(List<String> levels) {
    Set<Integer> wanted = new LinkedHashSet<>();
    for (String level : levels) {
      wanted.add(Integer.valueOf(level));
    }
    List<Integer> missing = new ArrayList<>(wanted);
    List<String> jars = new ArrayList<>();
    for (Sdk sdk : new DefaultSdkProvider(new MavenDependencyResolver()).getSdks()) {
      if (!wanted.contains(sdk.getApiLevel())) {
        continue;
      }
      if (!sdk.isSupported()) {
        throw new IllegalStateException(
            "Robolectric cannot run API " + sdk.getApiLevel() + ": " + sdk.getUnsupportedMessage());
      }
      Path jar = sdk.getJarPath();
      System.out.println("API " + sdk.getApiLevel() + " " + jar);
      jars.add(jar.toString());
      missing.remove(Integer.valueOf(sdk.getApiLevel()));
    }
    if (!missing.isEmpty()) {
      throw new IllegalStateException("Robolectric knows no runtime for API levels " + missing);
    }
    return jars;
  }
}
