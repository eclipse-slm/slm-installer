package org.eclipse.slm.tests.stack;

import org.junit.jupiter.api.DisplayName;

@DisplayName("Docker Swarm Deployment Capability")
public class DcDockerSwarmTest extends AbstractClusterCapabilityTest {

    public DcDockerSwarmTest() {
        super("Docker-Swarm");
    }
}
