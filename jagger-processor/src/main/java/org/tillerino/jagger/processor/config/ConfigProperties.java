package org.tillerino.jagger.processor.config;

import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.atomic.AtomicInteger;
import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;
import org.tillerino.jagger.annotations.Nullable;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.config.ConfigProperty.*;
import org.tillerino.jagger.processor.config.ConfigProperty.AnnotationConfigPropertyRetriever.AnnotationPropertyRetriever;
import org.tillerino.jagger.processor.features.IgnoreProperty;
import org.tillerino.jagger.processor.util.Annotations.AnnotationMirrorWrapper;

public class ConfigProperties {
    protected final JaggerContext ctx;

    private final Map<LocationKind, Retrievers> retrievers = new LinkedHashMap<>();

    private final AtomicInteger registerCounter = new AtomicInteger();

    public ConfigProperties(JaggerContext ctx) {
        this.ctx = ctx;

        addConfig(
                IgnoreProperty.TRANSIENT_FIELD,
                (element, __) -> element instanceof VariableElement ve
                                && ve.getModifiers().contains(Modifier.TRANSIENT)
                        ? Optional.of(new PropertyOccurrence<>(true, element + " is transient"))
                        : Optional.empty());
    }

    public <T> void addConfig(ConfigProperty<T> property, ConfigPropertyRetriever<T> retriever) {
        int registered = registerCounter.incrementAndGet();

        for (LocationKind locationKind : property.locationKind) {
            Retrievers forLocation = retrievers.computeIfAbsent(
                    locationKind, __ -> new Retrievers(new LinkedHashMap<>(), new ArrayList<>()));
            if (retriever instanceof AnnotationConfigPropertyRetriever<T> a) {
                forLocation
                        .annotationBased
                        .computeIfAbsent(a.annotationClass(), __ -> new ArrayList<>())
                        .add(new AnnRet<>(property, a, registered));
            } else {
                forLocation.other.add(new OtherRet<>(property, retriever, ctx, registered));
            }
        }
    }

    public <T> void addConfigAnnotation(
            ConfigProperty<T> property, String annotationClassName, AnnotationPropertyRetriever<T> retriever) {
        addConfig(property, new AnnotationConfigPropertyRetriever<>(annotationClassName, retriever));
    }

    List<InstantiatedProperty<?>> instantiate(Element element, LocationKind locationKind) {
        Retrievers retrievers = this.retrievers.get(locationKind);
        if (retrievers == null) {
            return List.of();
        }
        Map<String, AnnotationMirrorWrapper> allAnnotations = ctx.annotations.allAnnotations(element);
        List<Inst<?>> properties = null;
        for (Entry<String, AnnotationMirrorWrapper> entry : allAnnotations.entrySet()) {
            String qualifiedName = entry.getKey();
            AnnotationMirrorWrapper annotation = entry.getValue();
            List<AnnRet<?>> annRets = retrievers.annotationBased.get(qualifiedName);
            if (annRets != null) {
                for (AnnRet<?> annRet : annRets) {
                    Inst<?> inst = annRet.retrieve(element, locationKind, annotation);
                    if (inst != null) {
                        if (properties == null) {
                            properties = new ArrayList<>();
                        }
                        properties.add(inst);
                    }
                }
            }
        }
        for (OtherRet<?> otherRet : retrievers.other) {
            Inst<?> inst = otherRet.retrieve(element, locationKind);
            if (inst != null) {
                if (properties == null) {
                    properties = new ArrayList<>();
                }
                properties.add(inst);
            }
        }
        if (properties == null) {
            return List.of();
        }
        properties.sort(Inst.COMPARATOR);
        ArrayList<InstantiatedProperty<?>> merged = new ArrayList<>();
        for (Inst<?> property : properties) {
            if (merged.isEmpty()) {
                merged.add(property.value);
            } else {
                InstantiatedProperty<?> last = merged.get(merged.size() - 1);
                if (last.property() == property.prop) {
                    merged.set(
                            merged.size() - 1,
                            property.prop.merger.merge(
                                    (InstantiatedProperty) property.value, (InstantiatedProperty) last));
                } else {
                    merged.add(property.value);
                }
            }
        }
        return merged;
    }

    record Retrievers(Map<String, List<AnnRet<?>>> annotationBased, List<OtherRet<?>> other) {}

    record AnnRet<T>(ConfigProperty<T> prop, AnnotationConfigPropertyRetriever<T> ret, int registered) {
        @Nullable
        Inst<T> retrieve(Element element, LocationKind locationKind, AnnotationMirrorWrapper annotation) {
            PropertyOccurrence<T> occ = ret.value(element, annotation).orElse(null);
            if (occ != null) {
                return new Inst<>(
                        prop,
                        new InstantiatedProperty<>(prop, locationKind, occ.value(), occ.sourceLocation()),
                        registered);
            }
            return null;
        }
    }

    record OtherRet<T>(ConfigProperty<T> prop, ConfigPropertyRetriever<T> ret, JaggerContext ctx, int registered) {
        @Nullable
        Inst<T> retrieve(Element element, LocationKind locationKind) {
            PropertyOccurrence<T> occ = ret.retrieve(element, ctx).orElse(null);
            if (occ != null) {
                return new Inst<>(
                        prop,
                        new InstantiatedProperty<>(prop, locationKind, occ.value(), occ.sourceLocation()),
                        registered);
            }
            return null;
        }
    }

    record Inst<T>(ConfigProperty<T> prop, InstantiatedProperty<T> value, int retrieverRegistered) {
        public static final Comparator<Inst<?>> COMPARATOR = Comparator.<Inst<?>>comparingInt(inst -> inst.prop.index)
                .thenComparingInt(inst -> inst.retrieverRegistered);
    }
}
