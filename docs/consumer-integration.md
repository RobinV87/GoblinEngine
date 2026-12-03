# BookGoblin pilot: library packaging

The private engine repository builds a Maven repository bundle containing com.goblinengine:goblinengine-core:0.3.0 and com.goblinengine:goblinengine-android:0.3.0. The Android publication includes dependency metadata for core; core includes Jackson metadata. The package workflow uploads the bundle privately. No public publication or credentials are configured.

BookGoblin is public. Before adding a required dependency, choose an authorized distribution model that also works for its existing release workflows and contributors. A private package requires authenticated builds and does not provide anonymous reproducibility. Public binaries or vendored artifacts disclose engine implementation and require explicit approval. Do not commit credentials. A local extracted Maven bundle can be used for development.

Once a distribution model is selected, add the Maven repository in BookGoblin settings and implementation("com.goblinengine:goblinengine-android:0.3.0"), then add a dependency smoke test. Keep database, assets, signing, release workflows and application behavior unchanged during that first integration. Package verification is pending CI; no stable API or public release is implied.
