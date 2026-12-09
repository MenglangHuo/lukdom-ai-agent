package com.bronx.ai.tools;

import java.util.List;

/**
 * Contract implemented by each CRM domain {@code @Tool} bean so {@link ToolRegistry}
 * can expose both Spring AI callbacks and tool risk/permission metadata.
 */
public interface CrmToolModule {

    List<ToolDescriptor> descriptors();
}
