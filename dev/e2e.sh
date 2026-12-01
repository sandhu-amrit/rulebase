#!/bin/sh
# End to end, as a developer would use odmkit: installs the release zip into a throwaway home folder,
# registers a copy of the Miniloan sample with a Java XOM and a reference pack, points IBM's build at
# the stand-in compiler and Maven from the tests, then drives `odmkit mcp` over stdio through
# propose, approve, apply (with a BOM/XOM change), a failing build and undo (dev/mcp_e2e.py).
# Nothing outside the throwaway folder is touched. Run after ./mvnw verify (it needs the zip and
# the test classes): sh dev/e2e.sh
set -e
R=$(cd "$(dirname "$0")/.." && pwd)
VERSION=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$R/pom.xml" | head -1)
S=$(mktemp -d)
export HOME="$S/home" LC_ALL=C.UTF-8 PATH="$S/home/.local/bin:$PATH"
mkdir -p "$HOME" "$S/unzip" "$S/ws/miniloan-xom/src/main/java/miniloan" "$S/toolkit/references"
cd "$S/unzip" && unzip -q "$R/odmkit-app/target/odmkit-$VERSION.zip" && sh "odmkit-$VERSION/install.sh" >/dev/null
cp -r "$R/fixtures/miniloan" "$S/ws/miniloan"
echo '<projectDescription><name>miniloan-xom</name></projectDescription>' > "$S/ws/miniloan-xom/.project"
echo '<project/>' > "$S/ws/miniloan-xom/pom.xml"
cat > "$S/ws/miniloan-xom/src/main/java/miniloan/Borrower.java" <<'J'
package miniloan;

public class Borrower {
    private String name;
    private int creditScore;
    private int yearlyIncome;

    public String getName() { return name; }
    public int getCreditScore() { return creditScore; }
    public void setCreditScore(int creditScore) { this.creditScore = creditScore; }
    public int getYearlyIncome() { return yearlyIncome; }
    public void setYearlyIncome(int yearlyIncome) { this.yearlyIncome = yearlyIncome; }
}
J
cat > "$S/ws/miniloan-xom/src/main/java/miniloan/Loan.java" <<'J'
package miniloan;

public class Loan {
    private int amount;
    public int getAmount() { return amount; }
    public void reject() {}
}
J
printf '# Compiler errors\n\n## the rule does not compile\nCheck the literal: a message is a quoted string.\n' > "$S/toolkit/references/errors.md"
odmkit add "$S/ws" >/dev/null
odmkit reference add ibm-odm-toolkit "$S/toolkit" >/dev/null
: > "$S/rules-compiler.jar"
JAVA=$(command -v java); JAVA=$(readlink -f "$JAVA"); JDK=${JAVA%/bin/java}
CP="$R/odmkit-app/target/test-classes:$R/odmkit-changes/target/test-classes"
python3 - "$HOME/odmkit/config.yaml" "$S" "$JDK" "$JAVA" "$CP" <<'P'
import sys
p, s, jdk, java, cp = sys.argv[1:]
odm = f'''odm:
  buildCommand: "{s}/rules-compiler.jar"
  jdk: "{jdk}"
  compilerArgs: ["-cp", "{cp}", "odmkit.app.StandInCompiler", "{{properties}}"]
  maven: "{java}"
  xomBuildArgs: ["-cp", "{cp}", "odmkit.odm.StandInMaven", "{{project}}"]
'''
text = open(p).read()
open(p, "w").write(text.replace("odm: {}\n", odm))
P
odmkit doctor | grep -E 'PASS|WARN|FAIL'
python3 -I "$R/dev/mcp_e2e.py" "$S"
