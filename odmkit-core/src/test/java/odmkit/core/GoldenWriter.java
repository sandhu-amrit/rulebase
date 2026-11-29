package odmkit.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.export.ModelExporter;
import odmkit.core.index.Indexer;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.BomClass;
import odmkit.core.model.Model.BomMember;
import odmkit.core.model.Model.Phrase;
import odmkit.core.model.Model.TableColumn;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes a golden file: the model, the derived answers, and the answers to a battery of questions
 * generated from the fixture's own model. Re-record with
 * {@code ./mvnw -pl odmkit-core test -Dtest=GoldenTest -Dodmkit.golden.record=true}.
 */
final class GoldenWriter {
  private GoldenWriter() {}

  static ObjectNode document(Path folder, Path fixturesRoot) {
    Indexer.Built built = Indexer.build(folder);
    ObjectNode doc = ModelExporter.export(built);
    KnowledgeBase kb = KnowledgeBase.of(built);
    doc.set("derived", ModelExporter.derived(kb, fixturesRoot.toString()));
    doc.set("answers", answers(kb));
    return (ObjectNode) ModelExporter.canonical(doc);
  }

  private static final Pattern LABEL = Pattern.compile("<([^>]*)>");

  private static String filled(String text) {
    Matcher m = LABEL.matcher(text);
    StringBuilder sb = new StringBuilder();
    while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement("the " + m.group(1)));
    m.appendTail(sb);
    return sb.toString();
  }

  static ObjectNode answers(KnowledgeBase kb) {
    List<Artifact> artifacts = new ArrayList<>(kb.model.artifacts.values());
    artifacts.sort(Comparator.comparing(a -> a.id));
    List<Phrase> phrases = new ArrayList<>();
    for (Phrase p : kb.model.phrases.values()) if (p.kind.equals("navigation") || p.kind.equals("action")) phrases.add(p);
    phrases.sort(Comparator.comparing(p -> p.id));
    List<BomClass> classes = new ArrayList<>(kb.model.classes.values());
    classes.sort(Comparator.comparing(c -> c.fqn));
    List<BomMember> members = new ArrayList<>(kb.model.members.values());
    members.sort(Comparator.comparing(m -> m.id));
    List<Artifact> rules = artifacts.stream().filter(a -> a.type.equals("actionRule")).toList();
    List<Artifact> tables = artifacts.stream().filter(a -> a.type.equals("decisionTable")).toList();

    LinkedHashSet<String> terms = new LinkedHashSet<>();
    for (BomClass c : classes) terms.add(c.label != null ? c.label : c.name);
    for (BomMember m : members) terms.add(m.name);
    for (int i = 0; i < Math.min(20, phrases.size()); i++) terms.add(filled(phrases.get(i).text));
    for (BomClass c : classes) {
      String l = c.label != null ? c.label : c.name;
      terms.add(l.isEmpty() ? l : l.substring(0, l.length() - 1));
    }
    terms.add("debt ratio");
    terms.add("zzz unknown words");
    terms.remove("");

    LinkedHashSet<String> validate = new LinkedHashSet<>();
    for (Artifact r : rules) {
      if (r.conditions != null && !r.conditions.isEmpty()) validate.add(r.conditions);
      if (r.actions != null && !r.actions.isEmpty()) validate.add(r.actions);
    }
    for (Artifact t : tables) if (t.columns != null) for (TableColumn c : t.columns) validate.add(c.template);
    for (int i = 0; i < Math.min(20, phrases.size()); i++) validate.add(filled(phrases.get(i).text));
    validate.add("the colour of the moon is blue");
    validate.remove("");

    List<List<String>> candidates = new ArrayList<>();
    for (int i = 0; i < Math.min(15, phrases.size()); i++) candidates.add(List.of(filled(phrases.get(i).text)));
    List<String> firstMembers = new ArrayList<>();
    for (int i = 0; i < Math.min(3, members.size()); i++) firstMembers.add(members.get(i).name);
    candidates.add(firstMembers);
    candidates.add(List.of("something that is not there"));

    List<String> search = new ArrayList<>();
    for (Artifact r : rules) search.add(r.name);
    search.add("minimum");
    search.add("eligibility check");

    ObjectNode a = ModelExporter.JSON.createObjectNode();
    ObjectNode getArtifact = a.putObject("getArtifact");
    for (Artifact x : artifacts) getArtifact.set(x.id, strip(kb.getArtifact(x.id, null)));
    ObjectNode findTerms = a.putObject("findTerms");
    for (String q : terms) findTerms.set(q, strip(kb.findTerms(q, null)));
    ObjectNode validatePhrases = a.putObject("validatePhrases");
    for (String q : validate) validatePhrases.set(q, strip(kb.validatePhrases(List.of(q))));
    ObjectNode change = a.putObject("findChangeCandidates");
    for (List<String> t : candidates) change.set(String.join(" | ", t), strip(kb.findChangeCandidates(t, String.join(" ", t), null)));
    ObjectNode searchRules = a.putObject("searchRules");
    for (String q : search) searchRules.set(q, kb.searchRules(q, 10));
    ObjectNode listTerms = a.putObject("listTerms");
    listTerms.set("", strip(kb.listTerms(null, null, null)));
    for (BomClass c : classes) listTerms.set(c.fqn, strip(kb.listTerms(c.fqn, null, null)));
    return a;
  }

  private static JsonNode strip(ObjectNode node) {
    node.remove("checked");
    return node;
  }

  static void write(Path file, JsonNode doc) throws java.io.IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, ModelExporter.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(doc) + "\n", StandardCharsets.UTF_8);
  }
}
