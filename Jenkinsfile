#!groovy

def configurations = [
    [ platform: "linux", jdk: 25 ],
    [ platform: "windows", jdk: 21 ],
]
buildPlugin(
    useContainerAgent: false, // Set to false so Linux CI agents have Docker for Testcontainers tests
    configurations: configurations
)
