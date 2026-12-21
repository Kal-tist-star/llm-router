package io.github.kaltist.llmrouter.routing;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.provider.ProviderSpec;

import java.util.List;

/** Orders candidate providers by preference. The router tries them in the returned order. */
public interface RoutingStrategy {

    /**
     * @param candidates healthy providers, never empty
     * @return providers in the order they should be attempted; must contain the same elements, never null
     */
    List<ProviderSpec> order(List<ProviderSpec> candidates, ChatRequest request, RoutingContext context);
}