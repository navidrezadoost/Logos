fn main() {
    println!("cargo:rerun-if-env-changed=LOGOS_GEOMETRY_BUILD_HASH");
    let build_hash = std::env::var("LOGOS_GEOMETRY_BUILD_HASH")
        .unwrap_or_else(|_| "native-development-build".to_owned());
    println!("cargo:rustc-env=LOGOS_GEOMETRY_BUILD_HASH={build_hash}");
}
