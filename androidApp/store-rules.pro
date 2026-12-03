# R8 rules of the store build only (the `store` build type; PLAN.md A12, "Store builds without fetching from links").
# StoreBuild.enabled is always true there: R8 folds every check of it, so the code and texts of the features a store
# build leaves out (Add from link, Request Link, Search online, Find a music video, an item's source, ...) become
# unreachable and are removed. tools/store-scan.py checks the built app for their texts.
-assumevalues class io.siggi.togethertunes.shared.StoreBuild {
    boolean getEnabled() return true;
    boolean enabled return true;
}
