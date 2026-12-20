// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "StoryGlassPlayback",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "StoryGlassPlayback", targets: ["StoryGlassPlayback"])],
    targets: [
        .target(name: "StoryGlassPlayback"),
        .testTarget(name: "StoryGlassPlaybackTests", dependencies: ["StoryGlassPlayback"])
    ]
)
