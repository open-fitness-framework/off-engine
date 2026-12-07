package org.openfitnessframework.off.engine.registry;

/**
 * How the checks of plug-in JARs join a {@link CheckRegistry} (PROJ-19). In both ways every JAR
 * must carry a valid plug-in manifest ({@link PluginManifestFormat}), the checks are registered
 * from the manifest entries and the definition documents are read from the manifest paths, so both
 * give the same registry and the same digest.
 */
public enum PluginLoading {
  /**
   * The JARs are read as zip archives only: no class loader, no plug-in code (static initialisers,
   * constructors, {@code Check} methods, {@code DefinitionPlugin}s). A registry loaded this way
   * cannot run plug-in checks; it is for processes that run no checks themselves ({@code serve}
   * with the check runner, {@code publish}, {@code conformance info}, {@code checks list}).
   */
  MANIFEST_ONLY,
  /**
   * The classes are loaded in addition and must match the manifest exactly ({@link
   * org.openfitnessframework.off.engine.OfeCode#PLUGIN_MANIFEST_MISMATCH}); plug-in code runs in
   * this process (the check runner, {@code assess}, {@code serve} with {@code checks.runner=local},
   * {@code checks list --verify}).
   */
  LOAD_CLASSES
}
