#!/usr/bin/env bash
# gen.sh <version> <java|mvel> <extra-step yes|no>
V=$1; LANG_URI=$([ "$2" = java ] && echo http://www.java.com/java || echo http://www.mvel.org/2.0)
REJ=$([ "$2" = java ] && echo 'return "rejected".equals(decision);' || echo 'decision == "rejected"')
OK=$([ "$2" = java ] && echo 'return !"rejected".equals(decision);' || echo 'decision != "rejected"')
BIG=$([ "$2" = java ] && echo 'return amount > limit;' || echo 'amount &gt; limit')
SMALL=$([ "$2" = java ] && echo 'return amount <= limit;' || echo 'amount &lt;= limit')
[ "$2" = java ] && BIG="return amount &gt; limit;" && SMALL="return amount &lt;= limit;"
task() { cat <<T
  <userTask id="$1" name="$2">
    <ioSpecification><dataInput id="$1_in" name="TaskName"/><dataOutput id="$1_out" name="decision"/><inputSet><dataInputRefs>$1_in</dataInputRefs></inputSet><outputSet><dataOutputRefs>$1_out</dataOutputRefs></outputSet></ioSpecification>
    <dataInputAssociation><targetRef>$1_in</targetRef><assignment><from>$1</from><to>$1_in</to></assignment></dataInputAssociation>
    <dataOutputAssociation><sourceRef>$1_out</sourceRef><targetRef>decision</targetRef></dataOutputAssociation>
    <potentialOwner><resourceAssignmentExpression><formalExpression>GL_APPROVER</formalExpression></resourceAssignmentExpression></potentialOwner>
  </userTask>
T
}
flow() { if [ -z "$4" ]; then echo "  <sequenceFlow id=\"$1\" sourceRef=\"$2\" targetRef=\"$3\"/>"; else echo "  <sequenceFlow id=\"$1\" sourceRef=\"$2\" targetRef=\"$3\"><conditionExpression xsi:type=\"tFormalExpression\" language=\"$LANG_URI\">$4</conditionExpression></sequenceFlow>"; fi; }
cat <<X
<?xml version="1.0" encoding="UTF-8"?>
<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:drools="http://www.jboss.org/drools" id="d" targetNamespace="http://www.jboss.org/drools">
 <itemDefinition id="tLong" structureRef="Long"/><itemDefinition id="tString" structureRef="String"/>
 <process id="journal_approval" name="Journal approval" isExecutable="true" drools:packageName="dev.superengineer.gl" drools:version="$V">
  <property id="amount" itemSubjectRef="tLong"/><property id="limit" itemSubjectRef="tLong"/><property id="decision" itemSubjectRef="tString"/>
  <startEvent id="start"/>
$(task first "First approval")
  <exclusiveGateway id="g1" gatewayDirection="Diverging"/>
  <exclusiveGateway id="g2" gatewayDirection="Diverging"/>
$(task second "Second approval")
  <exclusiveGateway id="g3" gatewayDirection="Diverging"/>
  <exclusiveGateway id="join" gatewayDirection="Converging"/>
  <task id="post" name="Post journal" drools:taskName="PostJournal">
    <ioSpecification><dataInput id="post_amount" name="amount"/><inputSet><dataInputRefs>post_amount</dataInputRefs></inputSet><outputSet/></ioSpecification>
    <dataInputAssociation><sourceRef>amount</sourceRef><targetRef>post_amount</targetRef></dataInputAssociation>
  </task>
  <endEvent id="posted" name="Posted"/><endEvent id="rejected1" name="Rejected"/><endEvent id="rejected2" name="Rejected"/>
$(flow f1 start first)
$(flow f2 first g1)
$(flow f3 g1 rejected1 "$REJ")
$(flow f4 g1 g2 "$OK")
$([ "$3" = yes ] && task review "Manager review")
$(flow f5 g2 second "$BIG")
$(flow f6 g2 join "$SMALL")
$(flow f7 second g3)
$(flow f8 g3 rejected2 "$REJ")
$(if [ "$3" = yes ]; then flow f9 g3 review "$OK"; flow f10 review join; else flow f9 g3 join "$OK"; fi)
$(flow f12 join post)
$(flow f11 post posted)
 </process>
</definitions>
X
