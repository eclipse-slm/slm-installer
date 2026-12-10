package org.eclipse.slm.tests.stack;

import org.junit.jupiter.api.DisplayName;

@DisplayName("K3s Deployment Capability")
public class DcK3sTest extends AbstractClusterCapabilityTest {

    public DcK3sTest() {
        super("K3s");
    }
}
