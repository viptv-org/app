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
      resolve(args);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }

  private static void resolve(String[] args) {
    Set<Integer> wanted = new LinkedHashSet<>();
    for (String level : args) {
      wanted.add(Integer.valueOf(level));
    }
    List<Integer> missing = new ArrayList<>(wanted);
    for (Sdk sdk : new DefaultSdkProvider(new MavenDependencyResolver()).getSdks()) {
      if (!wanted.contains(sdk.getApiLevel())) {
        continue;
      }
      if (!sdk.isSupported()) {
        throw new IllegalStateException(
            "Robolectric cannot run API " + sdk.getApiLevel() + ": " + sdk.getUnsupportedMessage());
      }
      System.out.println("API " + sdk.getApiLevel() + " " + sdk.getJarPath());
      missing.remove(Integer.valueOf(sdk.getApiLevel()));
    }
    if (!missing.isEmpty()) {
      throw new IllegalStateException("Robolectric knows no runtime for API levels " + missing);
    }
  }
}