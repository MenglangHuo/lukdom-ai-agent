package com.bronx.ai.tools.annotation;

import java.util.List;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.service.ToolRegistry;

/**
 * Contract implemented by each CRM domain {@code @Tool} bean so {@link ToolRegistry}
 * can expose both Spring AI callbacks and tool risk/permission metadata.
 */
public interface CrmToolModule {

    List<ToolDescriptor> descriptors();
}
