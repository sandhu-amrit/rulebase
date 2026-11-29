package odmkit.core.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.model.Model.Warning;

/** The result of scanning a workspace for one decision service. */
public record WorkspaceScan(
    Path root,
    WorkspaceConfig config,
    String configHash,
    String decisionService,
    List<ProjectInfo> projects,
    List<WorkspaceFile> files,
    List<Warning> warnings,
    SortedMap<String, Integer> skipped,
    String branch,
    Map<String, FileStat> stats) {}
