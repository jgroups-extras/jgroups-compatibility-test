package org.jgroups.compatibility.operations;

import org.jgroups.annotations.Component;
import org.jgroups.annotations.Property;
import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.jmx.ResourceDMBean;
import org.jgroups.stack.Protocol;
import org.jgroups.util.Util;

import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.management.MBeanAttributeInfo;
import javax.management.MBeanInfo;
import javax.management.MBeanOperationInfo;
import javax.management.MBeanParameterInfo;

public final class ProtocolFeatures {

    private ProtocolFeatures() { }

    /**
     * A feature of a protocol that users rely on: a property they configure, or an attribute or operation they use
     * through JMX.
     * <p>
     * Two features are equal when they have the same protocol, kind, name and type, so a feature whose type changes is
     * no longer the same feature.
     * </p>
     *
     * @param protocol the fully qualified class name of the protocol, e.g. {@code org.jgroups.protocols.TCP}.
     * @param kind     what the feature is.
     * @param name     the property's name in XML, the attribute's name in JMX, or the operation's name in JMX followed by
     *                 its parameter types, e.g. {@code clearConnections(boolean)}.
     * @param type     the property's Java type, the attribute's type in JMX, or the operation's return type in JMX.
     * @author José Bolina
     * @since 1.0
     */
    public record Feature(String protocol, Kind kind, String name, String type) implements Serializable {

        /**
         * The kinds of feature.
         */
        public enum Kind {
            // A property set in XML, including those that JMX does not show.
            PROPERTY,
            // An attribute read or written through JMX.
            ATTRIBUTE,
            // An operation invoked through JMX.
            OPERATION
        }
    }

    /**
     * Returns an operation that lists the features of every protocol the node's JGroups version holds.
     * <p>
     * The scan covers every concrete protocol class of the JGroups jar, not only those in the node's stack, and
     * creates each one the way XML does, with its no-arg constructor. A protocol without an accessible no-arg
     * constructor cannot be configured in XML, and is left out. A protocol's features include those it inherits and
     * those of its components, whose property names carry the component's prefix.
     * </p>
     * <p>
     * A component exists in a fresh protocol only with its default implementation, or not at all when the protocol
     * creates it on start or XML picks it, such as a transport's bundler or the token of {@code AUTH}. So the scan
     * also gives each component, in turn, every implementation of its type the jar holds, and lists the features of
     * the protocol with it.
     * </p>
     *
     * @return the operation; its result holds the features of every protocol. It fails if a protocol's constructor
     * throws, so a protocol never goes missing without notice.
     */
    public static JGroupsOperation<Set<Feature>> scan() {
        return new Scan();
    }

    /**
     * Lists the features of every protocol.
     */
    private record Scan() implements JGroupsOperation<Set<Feature>> {

        @Override
        public Set<Feature> apply(JGroupsNodeContext ctx) throws Exception {
            List<Class<?>> classes = classes();
            Set<Feature> features = new HashSet<>();
            for (Class<?> type : classes) {
                if (!Protocol.class.isAssignableFrom(type))
                    continue;

                Protocol protocol = (Protocol) create(type);
                if (protocol == null)
                    continue;

                String name = type.getName();
                features.addAll(features(protocol, name));

                for (Field component : Util.getAllDeclaredFieldsWithAnnotations(type, Component.class)) {
                    for (Class<?> implementation : classes) {
                        if (!component.getType().isAssignableFrom(implementation))
                            continue;

                        Object instance = create(implementation);
                        if (instance == null)
                            continue;

                        Protocol configured = (Protocol) create(type);
                        Util.setField(component, configured, instance);
                        features.addAll(features(configured, name));
                    }
                }
            }

            return features;
        }

        /**
         * Creates an instance of a class the way XML does, with its no-arg constructor.
         *
         * @param type the concrete class.
         * @return the instance, or {@code null} if the class has no accessible no-arg constructor.
         * @throws ReflectiveOperationException if the constructor throws.
         */
        private static Object create(Class<?> type) throws ReflectiveOperationException {
            try {
                return type.getDeclaredConstructor().newInstance();
            } catch (NoSuchMethodException | IllegalAccessException e) {
                // XML cannot create such a class either.
                return null;
            }
        }

        /**
         * Returns the properties, attributes and operations of a protocol, with those of the components it holds.
         *
         * @param protocol the protocol.
         * @param name     the class name of the protocol.
         * @return the features.
         */
        private static Set<Feature> features(Protocol protocol, String name) {
            Set<Feature> features = new HashSet<>(properties(protocol, name, ""));
            Util.forAllComponents(protocol, (component, prefix) ->
                    features.addAll(properties(component, name, prefix + ".")));
            features.addAll(management(protocol, name));
            return features;
        }
    }

    /**
     * Returns every concrete class of the JGroups version the node runs.
     *
     * @return the concrete classes, the protocols and the implementations of their components among them.
     * @throws Exception if the jar or classes directory of JGroups cannot be read.
     */
    private static List<Class<?>> classes() throws Exception {
        Path location = Path.of(Protocol.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (Files.isDirectory(location))
            return classes(location);

        try (FileSystem jar = FileSystems.newFileSystem(location)) {
            return classes(jar.getPath("/"));
        }
    }

    /**
     * Returns every concrete protocol class under a root of class files.
     *
     * @param root the root of the class files, the jar's or the classes directory's.
     * @return the protocol classes.
     * @throws IOException if the files cannot be listed.
     */
    private static List<Class<?>> classes(Path root) throws IOException {
        List<Class<?>> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String path = root.relativize(file).toString();
                if (!path.endsWith(".class"))
                    continue;

                String className = path.substring(0, path.length() - ".class".length())
                        .replace(root.getFileSystem().getSeparator(), ".");

                Class<?> type;
                try {
                    type = Class.forName(className, false, Protocol.class.getClassLoader());
                } catch (ClassNotFoundException | LinkageError e) {
                    // A class that needs an optional dependency is not on the node's classpath.
                    continue;
                }

                // Interfaces count as abstract, too.
                if (!Modifier.isAbstract(type.getModifiers()))
                    found.add(type);
            }
        }
        return found;
    }

    /**
     * Adds the properties of a protocol or of one of its components, by the names XML sets them with.
     *
     * @param target   the protocol or component.
     * @param protocol the class name of the protocol.
     * @param prefix   the prefix of the names, empty for the protocol and the component's name and a dot for a
     *                 component.
     * @return the features to add to.
     */
    private static Set<Feature> properties(Object target, String protocol, String prefix) {
        Set<Feature> features = new HashSet<>();
        // XML sets a field by its property name, or by the field's name when the property has none.
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                Property property = field.getAnnotation(Property.class);
                if (property == null)
                    continue;

                String name = property.name().isEmpty()
                        ? field.getName()
                        : property.name();
                features.add(new Feature(protocol, Feature.Kind.PROPERTY, prefix + name, field.getType().getTypeName()));
            }
        }

        // XML sets a method property only through a method that takes the value.
        for (Method method : target.getClass().getMethods()) {
            Property property = method.getAnnotation(Property.class);
            if (property == null || method.getParameterCount() != 1)
                continue;

            String name = Util.methodNameToAttributeName(property.name().isEmpty() ? method.getName() : property.name());
            Feature f = new Feature(protocol, Feature.Kind.PROPERTY, prefix + name, method.getParameterTypes()[0].getTypeName());
            features.add(f);
        }

        return features;
    }

    /**
     * Adds the attributes and operations that JMX shows for a protocol and its components.
     *
     * @param protocol the protocol.
     * @param name     the class name of the protocol.
     * @return the features to add to.
     */
    private static Set<Feature> management(Protocol protocol, String name) {
        Set<Feature> features = new HashSet<>();

        // Without a filter, deprecated attributes count, too, as only a new minor version may remove them.
        MBeanInfo info = new ResourceDMBean(protocol).getMBeanInfo();
        for (MBeanAttributeInfo attribute : info.getAttributes()) {
            Feature f = new Feature(name, Feature.Kind.ATTRIBUTE, attribute.getName(), attribute.getType());
            features.add(f);
        }

        for (MBeanOperationInfo operation : info.getOperations()) {
            String parameters = Arrays.stream(operation.getSignature())
                    .map(MBeanParameterInfo::getType)
                    .collect(Collectors.joining(", "));
            Feature f = new Feature(name, Feature.Kind.OPERATION, operation.getName() + "(" + parameters + ")", operation.getReturnType());
            features.add(f);
        }

        return features;
    }
}
