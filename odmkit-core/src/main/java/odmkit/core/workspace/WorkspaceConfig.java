package odmkit.core.workspace;

import java.util.List;

/** The optional {@code .odmkit/config.yaml} of a workspace: settings that override the defaults for it. */
public final class WorkspaceConfig {
  public String decisionService;
  public List<String> include;
  public List<String> exclude;
  /** Vocabulary locale, for example {@code en_US}. Defaults to the locale most rules use. */
  public String locale;

  public String glossary;
}
